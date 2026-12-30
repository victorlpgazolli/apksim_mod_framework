package com.apksim.shim

import android.util.Log
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.atomic.AtomicLong

/**
 * Local HTTP capture proxy. ShimMain starts it on 127.0.0.1:0 and points
 * http(s).proxyHost/Port at it so HttpURLConnection / OkHttp traffic is logged.
 *
 * Each request is appended as one JSON line to the network log file
 * (-Dapksim.network.log). Forwarding is best-effort; on failure a synthetic
 * 200 is returned so offline smoke tests still complete after the log write.
 */
object NetworkCapture {
    private const val TAG = "APKSIM_SHIM"
    private const val CONNECT_TIMEOUT_MS = 3000
    private const val READ_TIMEOUT_MS = 5000

    private var server: ServerSocket? = null
    @Volatile
    var port: Int = 0
        private set
    @Volatile
    private var running = false
    @Volatile
    private var logFile: File? = null
    @Volatile
    private var upstreamHost: String = ""
    @Volatile
    private var upstreamPort: Int = 0
    private val seq = AtomicLong(0)
    private val logLock = Any()

    fun start(logPath: String, upstream: String? = null, upstreamPortNum: Int = 0): Int {
        if (running) return port
        return try {
            val f = File(logPath)
            f.parentFile?.mkdirs()
            logFile = f
            upstreamHost = upstream ?: ""
            upstreamPort = upstreamPortNum

            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress("127.0.0.1", 0), 64)
            server = ss
            port = ss.localPort
            running = true

            val t = Thread({
                while (running) {
                    try {
                        val client = ss.accept()
                        Thread({ handle(client) }, "netcap-${seq.incrementAndGet()}").apply {
                            isDaemon = true
                            start()
                        }
                    } catch (e: java.net.SocketException) {
                        if (running) Log.w(TAG, "NetworkCapture accept: ${e.message}")
                        break
                    } catch (e: Throwable) {
                        if (running) Log.w(TAG, "NetworkCapture accept error", e)
                    }
                }
            }, "apksim-network-capture")
            t.isDaemon = true
            t.start()

            System.setProperty("apksim.network.capture.port", port.toString())
            installProxySelector()
            Log.i(TAG, "NetworkCapture started 127.0.0.1:$port log=$logPath")
            port
        } catch (t: Throwable) {
            Log.e(TAG, "NetworkCapture.start failed", t)
            running = false
            -1
        }
    }

    /**
     * Android's runtime replaces ProxySelector and may clear http.proxyHost
     * system properties after network init. Install a dedicated selector that
     * always routes through this capture (honoring nonProxyHosts from controls).
     */
    private fun installProxySelector() {
        try {
            val nonProxy = System.getProperty("http.nonProxyHosts")
                ?.split('|')?.map { it.trim() }?.filter { it.isNotEmpty() }
                ?: listOf("localhost", "127.0.0.1", "*.local")
            val selector = object : java.net.ProxySelector() {
                override fun select(uri: java.net.URI): MutableList<java.net.Proxy> {
                    val host = uri.host ?: ""
                    val bypass = nonProxy.any { pattern ->
                        when {
                            pattern.startsWith("*.") ->
                                host.endsWith(pattern.substring(1))
                            pattern == "*" -> true
                            else -> host.equals(pattern, ignoreCase = true)
                        }
                    }
                    return if (bypass) {
                        mutableListOf(java.net.Proxy.NO_PROXY)
                    } else {
                        mutableListOf(
                            java.net.Proxy(
                                java.net.Proxy.Type.HTTP,
                                InetSocketAddress("127.0.0.1", port)
                            )
                        )
                    }
                }

                override fun connectFailed(
                    uri: java.net.URI?,
                    sa: java.net.SocketAddress?,
                    ioe: java.io.IOException?
                ) {
                }
            }
            java.net.ProxySelector.setDefault(selector)
            Log.i(TAG, "NetworkCapture ProxySelector installed (nonProxy=$nonProxy)")
        } catch (t: Throwable) {
            Log.w(TAG, "NetworkCapture installProxySelector failed: $t")
        }
    }

    fun stop() {
        running = false
        try {
            server?.close()
        } catch (_: Throwable) {
        }
        server = null
        port = 0
    }

    fun isRunning(): Boolean = running

    private fun handle(client: Socket) {
        try {
            client.use { sock ->
                sock.soTimeout = READ_TIMEOUT_MS
                sock.tcpNoDelay = true
                val inp = sock.getInputStream()
                val out = sock.getOutputStream()

                val requestLine = readLine(inp) ?: return
                if (requestLine.isBlank()) return

                val headerBuilder = StringBuilder()
                var contentLength = 0
                while (true) {
                    val line = readLine(inp) ?: break
                    if (line.isEmpty()) break
                    headerBuilder.append(line).append("\r\n")
                    if (line.startsWith("Content-Length:", ignoreCase = true)) {
                        contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                    }
                }
                if (contentLength < 0 || contentLength > 10 * 1024 * 1024) contentLength = 0
                val body = if (contentLength > 0) readFully(inp, contentLength) else ByteArray(0)

                val headerBytes = headerBuilder.toString().toByteArray(Charsets.ISO_8859_1)
                val rawBytes =
                    (requestLine + "\r\n").toByteArray(Charsets.ISO_8859_1) + headerBytes + "\r\n".toByteArray(
                        Charsets.ISO_8859_1
                    ) + body
                val raw = String(rawBytes, Charsets.ISO_8859_1)

                val parts = requestLine.split(' ')
                val method = parts.getOrElse(0) { "?" }
                val target = parts.getOrElse(1) { "" }

                appendEntry(method, target, rawBytes.size, raw)

                when {
                    method.equals("CONNECT", ignoreCase = true) -> {
                        // Long-lived TLS tunnel: no read timeout on the client socket.
                        try {
                            sock.soTimeout = 0
                        } catch (_: Throwable) {
                        }
                        handleConnect(sock, target, out)
                    }
                    else ->
                        handleForwardOrSynthetic(sock, requestLine, headerBuilder.toString(), body, out)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "NetworkCapture handle failed: $t")
        } finally {
            try {
                client.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun handleConnect(sock: Socket, target: String, out: OutputStream) {
        val hostPort = target.split(':')
        val host = hostPort.getOrElse(0) { "" }
        val portNum = hostPort.getOrNull(1)?.toIntOrNull() ?: 443
        var upstream: Socket? = null
        try {
            upstream = java.net.Socket()
            upstream.connect(InetSocketAddress(host, portNum), CONNECT_TIMEOUT_MS)
            // Tunnel is long-lived: no soTimeout on either side (idle is normal).
            upstream.soTimeout = 0
            out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
            out.flush()

            // Bidirectional tunnel: both directions must pump concurrently.
            // Sequential pumps deadlock — client waits for ServerHello while
            // we block reading more from the client (observed as app timeouts).
            val clientIn = sock.getInputStream()
            val clientOut = out
            val upIn = upstream.getInputStream()
            val upOut = upstream.getOutputStream()

            val toUp = Thread({
                try {
                    pump(clientIn, upOut)
                } catch (_: Throwable) {
                } finally {
                    try {
                        upstream.shutdownOutput()
                    } catch (_: Throwable) {
                    }
                }
            }, "netcap-tun-c2u")
            val toClient = Thread({
                try {
                    pump(upIn, clientOut)
                } catch (_: Throwable) {
                } finally {
                    try {
                        sock.shutdownOutput()
                    } catch (_: Throwable) {
                    }
                }
            }, "netcap-tun-u2c")
            toUp.isDaemon = true
            toClient.isDaemon = true
            toUp.start()
            toClient.start()
            toUp.join()
            toClient.join()
        } catch (t: Throwable) {
            Log.w(TAG, "CONNECT $target failed: $t")
            try {
                out.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n".toByteArray())
                out.flush()
            } catch (_: Throwable) {
            }
        } finally {
            try {
                upstream?.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun handleForwardOrSynthetic(
        sock: Socket,
        requestLine: String,
        headers: String,
        body: ByteArray,
        out: OutputStream
    ) {
        val parts = requestLine.split(' ')
        val method = parts.getOrElse(0) { "GET" }
        val absolute = parts.getOrElse(1) { "" }
        val version = parts.getOrElse(2) { "HTTP/1.1" }

        val forwarded = try {
            if (upstreamHost.isNotBlank() && upstreamPort > 0) {
                // Chain through configured external proxy (absolute-form request).
                java.net.Socket().use { up ->
                    up.connect(InetSocketAddress(upstreamHost, upstreamPort), CONNECT_TIMEOUT_MS)
                    up.soTimeout = READ_TIMEOUT_MS
                    val uOut = up.getOutputStream()
                    val req = buildString {
                        append(requestLine).append("\r\n")
                        append(headers)
                        if (body.isNotEmpty() && !headers.contains("Content-Length:", ignoreCase = true)) {
                            append("Content-Length: ${body.size}\r\n")
                        }
                        append("\r\n")
                    }
                    uOut.write(req.toByteArray(Charsets.ISO_8859_1))
                    if (body.isNotEmpty()) uOut.write(body)
                    uOut.flush()
                    val resp = readAll(up.getInputStream())
                    if (resp.isNotEmpty()) {
                        out.write(resp)
                        out.flush()
                        true
                    } else {
                        false
                    }
                }
            } else {
                val url = URL(absolute)
                val host = url.host
                val portNum = url.port.takeIf { it != -1 } ?: if (url.protocol == "https") 443 else 80
                val path = (url.path.ifBlank { "/" }) + (url.query?.let { "?$it" } ?: "")

                java.net.Socket().use { up ->
                    up.connect(InetSocketAddress(host, portNum), CONNECT_TIMEOUT_MS)
                    up.soTimeout = READ_TIMEOUT_MS
                    val uOut = up.getOutputStream()
                    val req = buildString {
                        append("$method $path $version\r\n")
                        append(headers)
                        if (body.isNotEmpty() && !headers.contains("Content-Length:", ignoreCase = true)) {
                            append("Content-Length: ${body.size}\r\n")
                        }
                        append("\r\n")
                    }
                    uOut.write(req.toByteArray(Charsets.ISO_8859_1))
                    if (body.isNotEmpty()) uOut.write(body)
                    uOut.flush()

                    val uIn = up.getInputStream()
                    val resp = readAll(uIn)
                    if (resp.isNotEmpty()) {
                        out.write(resp)
                        out.flush()
                        true
                    } else {
                        false
                    }
                }
            }
        } catch (_: Throwable) {
            false
        }

        if (!forwarded) {
            val payload = "apksim-capture"
            val resp = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: text/plain\r\n")
                append("Content-Length: ${payload.length}\r\n")
                append("Connection: close\r\n")
                append("\r\n")
                append(payload)
            }
            try {
                out.write(resp.toByteArray(Charsets.ISO_8859_1))
                out.flush()
            } catch (_: Throwable) {
            }
        }
    }

    private fun appendEntry(method: String, url: String, size: Int, raw: String) {
        val f = logFile ?: return
        val id = seq.incrementAndGet()
        val ts = System.currentTimeMillis()
        val line = buildString {
            append('{')
            append("\"id\":").append(id).append(',')
            append("\"ts\":").append(ts).append(',')
            append("\"method\":\"").append(jsonEscape(method)).append("\",")
            append("\"url\":\"").append(jsonEscape(url)).append("\",")
            append("\"size\":").append(size).append(',')
            append("\"raw\":\"").append(jsonEscape(raw)).append('"')
            append('}')
            append('\n')
        }
        synchronized(logLock) {
            try {
                f.appendText(line, Charsets.UTF_8)
            } catch (t: Throwable) {
                Log.w(TAG, "NetworkCapture log write failed: $t")
            }
        }
    }

    private fun jsonEscape(s: String): String {
        val sb = StringBuilder(s.length + 16)
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c.code < 0x20) {
                    sb.append("\\u").append(String.format("%04x", c.code))
                } else {
                    sb.append(c)
                }
            }
        }
        return sb.toString()
    }

    private fun readLine(inp: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = inp.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (sb.isNotEmpty() && sb.last() == '\r') sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(b.toChar())
        }
    }

    private fun readFully(inp: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = inp.read(buf, off, n - off)
            if (r < 0) break
            off += r
        }
        return if (off == n) buf else buf.copyOf(off)
    }

    private fun readAll(inp: InputStream): ByteArray {
        val bos = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val r = try {
                inp.read(buf)
            } catch (_: Throwable) {
                -1
            }
            if (r < 0) break
            bos.write(buf, 0, r)
        }
        return bos.toByteArray()
    }

    private fun pump(src: InputStream, dst: OutputStream) {
        val buf = ByteArray(8192)
        try {
            while (true) {
                val r = src.read(buf)
                if (r < 0) break
                dst.write(buf, 0, r)
                dst.flush()
            }
        } catch (_: Throwable) {
        }
    }
}
