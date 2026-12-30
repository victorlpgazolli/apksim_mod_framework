package com.apksim.controls

import org.json.JSONObject

/**
 * In-process reader for hooks (Android/org.json — no kotlinx on the shim classpath).
 * Reads the same ~/.apksim/controls.json the desktop app writes.
 *
 * Path: -Dapksim.controls.path (injected by apksim-shim) → $APKSIM_CONTROLS → ~/.apksim/controls.json
 */
object HookControls {

    data class LocationCfg(
        val enabled: Boolean = true,
        val latitude: Double = -23.5505,
        val longitude: Double = -46.6333,
        val altitude: Double = 760.0,
        val accuracy: Float = 5f
    )

    data class BatteryCfg(
        val level: Int = 100,
        val scale: Int = 100,
        val status: Int = 5,
        val health: Int = 2,
        val plugged: Int = 1,
        val voltage: Int = 4350,
        val temperature: Int = 250,
        val technology: String = "Li-ion",
        val charging: Boolean = true
    )

    data class CellularCfg(
        val networkType: Int = 13,
        val dataNetworkType: Int = 13,
        val voiceNetworkType: Int = 13,
        val signalDbm: Int = -75,
        val voiceState: Int = 0,
        val dataState: Int = 2,
        val roaming: Boolean = false,
        val metered: Boolean = true,
        val operatorName: String = "Vivo",
        val operator: String = "72405",
        val simOperator: String = "72405",
        val simOperatorName: String = "Vivo"
    )

    data class NetworkCfg(
        val enabled: Boolean = false,
        val host: String = "",
        val port: Int = 0,
        val nonProxyHosts: String = "localhost|127.0.0.1|*.local"
    )

    data class Snapshot(
        val location: LocationCfg = LocationCfg(),
        val battery: BatteryCfg = BatteryCfg(),
        val cellular: CellularCfg = CellularCfg(),
        val network: NetworkCfg = NetworkCfg()
    )

    @Volatile private var cached: Snapshot? = null
    @Volatile private var lastMtime: Long = -1L
    @Volatile private var lastPath: String = ""

    fun configPath(): String {
        System.getProperty("apksim.controls.path")?.takeIf { it.isNotBlank() }?.let { return it }
        System.getenv("APKSIM_CONTROLS")?.takeIf { it.isNotBlank() }?.let { return it }
        val home = System.getProperty("user.home") ?: return ".apksim/controls.json"
        return "$home/.apksim/controls.json"
    }

    fun load(): Snapshot {
        val path = configPath()
        val file = java.io.File(path)
        val mtime = if (file.isFile) file.lastModified() else -1L
        if (mtime == lastMtime && path == lastPath) {
            cached?.let { return it }
        }
        val result = if (file.isFile) {
            try {
                parse(file.readText(Charsets.UTF_8))
            } catch (_: Throwable) {
                Snapshot()
            }
        } else {
            Snapshot()
        }
        cached = result
        lastMtime = mtime
        lastPath = path
        return result
    }

    @JvmStatic fun location(): LocationCfg = load().location
    @JvmStatic fun battery(): BatteryCfg = load().battery
    @JvmStatic fun cellular(): CellularCfg = load().cellular
    @JvmStatic fun network(): NetworkCfg = load().network

    /**
     * Apply proxy system properties.
     * When capturePort > 0, traffic is routed through the local NetworkCapture proxy
     * (127.0.0.1:capturePort) so requests appear in the desktop Network list.
     * controls.json nonProxyHosts still applies. An external MITM proxy configured
     * in Network settings is chained by NetworkCapture as upstream (when enabled).
     * Call early from ShimMain, before any HTTP client is created.
     */
    @JvmStatic
    @JvmOverloads
    fun applyProxySystemProperties(capturePort: Int = -1) {
        val net = network()
        if (capturePort > 0) {
            System.setProperty("http.proxyHost", "127.0.0.1")
            System.setProperty("http.proxyPort", capturePort.toString())
            System.setProperty("https.proxyHost", "127.0.0.1")
            System.setProperty("https.proxyPort", capturePort.toString())
            if (net.nonProxyHosts.isNotBlank()) {
                System.setProperty("http.nonProxyHosts", net.nonProxyHosts)
            }
            android.util.Log.i(
                "APKSIM_SHIM",
                "proxy -> capture 127.0.0.1:$capturePort nonProxyHosts=${net.nonProxyHosts} " +
                    "upstream=${if (net.enabled) "${net.host}:${net.port}" else "direct"}"
            )
        } else if (net.enabled && net.host.isNotBlank() && net.port > 0) {
            System.setProperty("http.proxyHost", net.host)
            System.setProperty("http.proxyPort", net.port.toString())
            System.setProperty("https.proxyHost", net.host)
            System.setProperty("https.proxyPort", net.port.toString())
            if (net.nonProxyHosts.isNotBlank()) {
                System.setProperty("http.nonProxyHosts", net.nonProxyHosts)
            }
            android.util.Log.i(
                "APKSIM_SHIM",
                "proxy applied: ${net.host}:${net.port} nonProxyHosts=${net.nonProxyHosts}"
            )
        } else {
            System.clearProperty("http.proxyHost")
            System.clearProperty("http.proxyPort")
            System.clearProperty("https.proxyHost")
            System.clearProperty("https.proxyPort")
            System.clearProperty("http.nonProxyHosts")
        }
    }

    private fun parse(text: String): Snapshot {
        val root = JSONObject(text)
        val loc = root.optJSONObject("location")
        val bat = root.optJSONObject("battery")
        val cel = root.optJSONObject("cellular")
        val net = root.optJSONObject("network")

        val location = LocationCfg(
            enabled = loc?.optBoolean("enabled", true) ?: true,
            latitude = loc?.optDouble("latitude", -23.5505) ?: -23.5505,
            longitude = loc?.optDouble("longitude", -46.6333) ?: -46.6333,
            altitude = loc?.optDouble("altitude", 760.0) ?: 760.0,
            accuracy = (loc?.optDouble("accuracy", 5.0) ?: 5.0).toFloat()
        )

        val battery = BatteryCfg(
            level = bat?.optInt("level", 100) ?: 100,
            scale = bat?.optInt("scale", 100) ?: 100,
            status = bat?.optInt("status", 5) ?: 5,
            health = bat?.optInt("health", 2) ?: 2,
            plugged = bat?.optInt("plugged", 1) ?: 1,
            voltage = bat?.optInt("voltage", 4350) ?: 4350,
            temperature = bat?.optInt("temperature", 250) ?: 250,
            technology = bat?.optString("technology", "Li-ion") ?: "Li-ion",
            charging = bat?.optBoolean("charging", true) ?: true
        )

        val defNet = 13
        val cellular = CellularCfg(
            networkType = cel?.optInt("networkType", defNet) ?: defNet,
            dataNetworkType = cel?.optInt("dataNetworkType", defNet) ?: defNet,
            voiceNetworkType = cel?.optInt("voiceNetworkType", defNet) ?: defNet,
            signalDbm = cel?.optInt("signalDbm", -75) ?: -75,
            voiceState = cel?.optInt("voiceState", 0) ?: 0,
            dataState = cel?.optInt("dataState", 2) ?: 2,
            roaming = cel?.optBoolean("roaming", false) ?: false,
            metered = cel?.optBoolean("metered", true) ?: true,
            operatorName = cel?.optString("operatorName", "Vivo") ?: "Vivo",
            operator = cel?.optString("operator", "72405") ?: "72405",
            simOperator = cel?.optString("simOperator", "72405") ?: "72405",
            simOperatorName = cel?.optString("simOperatorName", "Vivo") ?: "Vivo"
        )

        val network = NetworkCfg(
            enabled = net?.optBoolean("enabled", false) ?: false,
            host = net?.optString("host", "") ?: "",
            port = net?.optInt("port", 0) ?: 0,
            nonProxyHosts = net?.optString("nonProxyHosts", "localhost|127.0.0.1|*.local")
                ?: "localhost|127.0.0.1|*.local"
        )

        return Snapshot(location, battery, cellular, network)
    }
}
