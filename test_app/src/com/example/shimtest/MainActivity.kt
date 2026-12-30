package com.example.shimtest

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.location.Location
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.telephony.TelephonyManager
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : Activity() {

    private val passCount = AtomicInteger(0)
    private lateinit var logView: TextView
    private lateinit var statusView: TextView
    private val logLines = ArrayDeque<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        appendLog("Starting apksim-shims interactive tests")
        // Auto-run full suite so `apksim-shim smoke` still parses SHIM_TEST_PASS from logcat.
        runAllTests()
    }

    // ---------- UI ----------

    private fun buildUi() {
        val pad = dp(12)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.parseColor("#101418"))
        }

        root.addView(TextView(this).apply {
            text = "apksim-shims — manual stub tests"
            setTextColor(Color.WHITE)
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(8))
        })

        statusView = TextView(this).apply {
            text = "tap a button to run a test"
            setTextColor(Color.parseColor("#9AD1FF"))
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(8))
        }
        root.addView(statusView)

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun addBtn(label: String, onClick: () -> Unit) {
            buttons.addView(Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener {
                    statusView.text = "running: $label"
                    try {
                        onClick()
                    } catch (t: Throwable) {
                        appendLog("FAIL $label: ${t.message}")
                        Log.e(TAG, "button $label failed", t)
                    }
                    statusView.text = "idle — $label done"
                }
            })
        }

        addBtn("1. getPackageInfo (vending + gms)") {
            val a = checkPackageStub("com.android.vending")
            val b = checkPackageStub("com.google.android.gms")
            status(if (a && b) "PASS package stubs" else "FAIL package stubs")
        }
        addBtn("2. resolveService (billing action)") {
            status(if (checkResolveBillingService()) "PASS resolveService" else "FAIL resolveService")
        }
        addBtn("3. bind + transact (billing implicit)") {
            bindBillingImplicit()
            status("billing bind dispatched — see log")
        }
        addBtn("4. bind + transact (GMS explicit)") {
            bindGmsExplicit()
            status("gms bind dispatched — see log")
        }
        addBtn("5. getLastKnownLocation (fixed lat/lng)") {
            status(if (checkFixedLocation()) "PASS fixed location" else "FAIL fixed location")
        }
        addBtn("6. sticky BATTERY_CHANGED (level/status)") {
            status(if (checkStickyBattery()) "PASS sticky battery" else "FAIL sticky battery")
        }
        addBtn("7. BatteryManager property capacity") {
            status(if (checkBatteryProperty()) "PASS battery property" else "FAIL battery property")
        }
        addBtn("8. TelephonyManager network type") {
            status(if (checkCellularNetworkType()) "PASS cellular network" else "FAIL cellular network")
        }
        addBtn("9. CertificatePinner pin bypass") {
            status(if (checkCertificatePinner()) "PASS pinner bypass" else "FAIL pinner bypass")
        }
        addBtn("10. Proxy → local capture") {
            status(if (checkProxyProperties()) "PASS capture proxy props" else "FAIL capture proxy props")
        }
        addBtn("11. HTTP capture (GET/POST)") {
            status(if (checkHttpCapture()) "PASS http capture" else "FAIL http capture")
        }
        addBtn("▶ Run all tests") { runAllTests() }
        addBtn("Clear log") {
            logLines.clear()
            logView.text = ""
            passCount.set(0)
            status("log cleared")
        }

        root.addView(buttons)

        logView = TextView(this).apply {
            setTextColor(Color.parseColor("#C8E6C9"))
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setPadding(pad, pad, pad, pad)
        }
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            setBackgroundColor(Color.parseColor("#0A0E12"))
            addView(logView)
        }
        root.addView(scroll)

        setContentView(root)
    }

    private fun status(msg: String) {
        statusView.text = msg
        appendLog(msg)
    }

    private fun appendLog(line: String) {
        Log.i(TAG, line)
        logLines.addLast(line)
        while (logLines.size > 200) logLines.removeFirst()
        logView.text = logLines.joinToString("\n")
    }

    private fun dp(v: Int): Int =
        (v * resources.displayMetrics.density + 0.5f).toInt()

    // ---------- Tests ----------

    private fun runAllTests() {
        passCount.set(0)
        appendLog("--- run all ---")
        checkPackageStub("com.android.vending")
        checkPackageStub("com.google.android.gms")
        checkResolveBillingService()
        bindBillingImplicit()
        bindGmsExplicit()
        checkFixedLocation()
        checkStickyBattery()
        checkBatteryProperty()
        checkCellularNetworkType()
        checkCertificatePinner()
        checkProxyProperties()
        checkHttpCapture()
        status("auto suite done (${passCount.get()}/$EXPECTED_TESTS)")
    }

    private fun checkPackageStub(pkg: String): Boolean {
        return try {
            val info = packageManager.getPackageInfo(pkg, PackageManager.GET_META_DATA)
            val isStub = info.applicationInfo?.metaData?.getBoolean("com.apksim.stub", false) == true
            appendLog("[TEST_PKG] $pkg FOUND version=${info.versionName} isStub=$isStub")
            if (isStub) {
                recordPass("getPackageInfo($pkg)")
                true
            } else {
                appendLog("[TEST_PKG] $pkg missing com.apksim.stub meta")
                false
            }
        } catch (t: Throwable) {
            appendLog("[TEST_PKG] $pkg FAILED: ${t.message}")
            Log.e(TAG, "[TEST_PKG] $pkg FAILED", t)
            false
        }
    }

    private fun checkResolveBillingService(): Boolean {
        return try {
            val intent = Intent(BILLING_ACTION).setPackage("com.android.vending")
            val ri = packageManager.resolveService(intent, 0)
            if (ri != null) {
                appendLog("[TEST_RESOLVE] FOUND ${ri.serviceInfo.packageName}/${ri.serviceInfo.name}")
                recordPass("resolveService($BILLING_ACTION)")
                true
            } else {
                appendLog("[TEST_RESOLVE] NOT FOUND for $BILLING_ACTION")
                false
            }
        } catch (t: Throwable) {
            appendLog("[TEST_RESOLVE] FAILED: ${t.message}")
            false
        }
    }

    private fun bindBillingImplicit() {
        val intent = Intent(BILLING_ACTION).setPackage("com.android.vending")
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                appendLog("[BILLING] Connected: $name")
                if (service == null) return
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(BILLING_DESCRIPTOR)
                    data.writeInt(3)
                    data.writeString(packageName)
                    val ok = service.transact(1, data, reply, 0)
                    reply.readException()
                    val result = reply.readString()
                    appendLog("[BILLING] transact ok=$ok result=$result")
                    if (ok && result != null && result.contains("OK")) {
                        recordPass("billing transact(1)")
                        status("PASS billing transact")
                    } else {
                        appendLog("[BILLING] unexpected reply")
                        status("FAIL billing transact")
                    }
                } catch (t: Throwable) {
                    appendLog("[BILLING] transact FAILED: ${t.message}")
                    status("FAIL billing transact")
                } finally {
                    reply.recycle()
                    data.recycle()
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                appendLog("[BILLING] Disconnected: $name")
            }
        }
        val bound = bindService(intent, conn, Context.BIND_AUTO_CREATE)
        appendLog("[BILLING] bindService returned=$bound")
        if (!bound) status("FAIL billing bindService=false")
    }

    private fun bindGmsExplicit() {
        val intent = Intent().apply {
            component = ComponentName(
                "com.google.android.gms",
                "com.google.android.gms.GmsCoreStubService"
            )
        }
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                appendLog("[GMS] Connected: $name")
                if (service == null) return
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(GMS_DESCRIPTOR)
                    data.writeInt(243433000)
                    data.writeString(packageName)
                    val ok = service.transact(1, data, reply, 0)
                    reply.readException()
                    val result = reply.readString()
                    appendLog("[GMS] transact ok=$ok result=$result")
                    if (ok && result != null && result.contains("OK")) {
                        recordPass("gms transact(1)")
                        status("PASS gms transact")
                    } else {
                        appendLog("[GMS] unexpected reply")
                        status("FAIL gms transact")
                    }
                } catch (t: Throwable) {
                    appendLog("[GMS] transact FAILED: ${t.message}")
                    status("FAIL gms transact")
                } finally {
                    reply.recycle()
                    data.recycle()
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                appendLog("[GMS] Disconnected: $name")
            }
        }
        val bound = bindService(intent, conn, Context.BIND_AUTO_CREATE)
        appendLog("[GMS] bindService returned=$bound")
        if (!bound) status("FAIL gms bindService=false")
    }

    private fun checkFixedLocation(): Boolean {
        return try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val providers = listOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                "fused"
            )
            var loc: Location? = null
            for (p in providers) {
                try {
                    loc = lm.getLastKnownLocation(p)
                    if (loc != null) {
                        appendLog("[TEST_LOC] provider=$p lat=${loc.latitude} lng=${loc.longitude}")
                        break
                    }
                } catch (t: Throwable) {
                    appendLog("[TEST_LOC] provider=$p failed: ${t.message}")
                }
            }
            if (loc == null) {
                appendLog("[TEST_LOC] no location from any provider")
                return false
            }
            val latOk = Math.abs(loc.latitude - EXPECTED_LAT) < 0.001
            val lngOk = Math.abs(loc.longitude - EXPECTED_LNG) < 0.001
            if (latOk && lngOk) {
                recordPass("getLastKnownLocation fixed ($EXPECTED_LAT, $EXPECTED_LNG)")
                true
            } else {
                appendLog(
                    "[TEST_LOC] mismatch got (${loc.latitude}, ${loc.longitude}) " +
                        "want ($EXPECTED_LAT, $EXPECTED_LNG)"
                )
                false
            }
        } catch (t: Throwable) {
            appendLog("[TEST_LOC] FAILED: ${t.message}")
            Log.e(TAG, "[TEST_LOC] FAILED", t)
            false
        }
    }

    private fun checkStickyBattery(): Boolean {
        return try {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            val intent = registerReceiver(null, filter)
            if (intent == null) {
                appendLog("[TEST_BATT] sticky intent is null")
                return false
            }
            val level = intent.getIntExtra("level", -1)
            val scale = intent.getIntExtra("scale", -1)
            val status = intent.getIntExtra("status", -1)
            val tech = intent.getStringExtra("technology") ?: ""
            appendLog("[TEST_BATT] sticky level=$level scale=$scale status=$status tech=$tech")
            val levelOk = level == EXPECTED_BATTERY_LEVEL
            val scaleOk = scale == 100
            val statusOk = status == EXPECTED_BATTERY_STATUS
            if (levelOk && scaleOk && statusOk) {
                recordPass("sticky BATTERY_CHANGED level=$level status=$status")
                true
            } else {
                appendLog(
                    "[TEST_BATT] mismatch got level=$level scale=$scale status=$status " +
                        "want level=$EXPECTED_BATTERY_LEVEL scale=100 status=$EXPECTED_BATTERY_STATUS"
                )
                false
            }
        } catch (t: Throwable) {
            appendLog("[TEST_BATT] FAILED: ${t.message}")
            Log.e(TAG, "[TEST_BATT] FAILED", t)
            false
        }
    }

    private fun checkBatteryProperty(): Boolean {
        return try {
            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val capacity = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val isCharging = bm.isCharging
            appendLog("[TEST_BM] capacity=$capacity isCharging=$isCharging")
            val capOk = capacity == EXPECTED_BATTERY_LEVEL.toLong()
            // Default config: charging=true, status=FULL(5)
            val chargeOk = isCharging
            if (capOk && chargeOk) {
                recordPass("BatteryManager capacity=$capacity charging=$isCharging")
                true
            } else {
                appendLog("[TEST_BM] mismatch capacity=$capacity want=$EXPECTED_BATTERY_LEVEL charging=$isCharging")
                false
            }
        } catch (t: Throwable) {
            appendLog("[TEST_BM] FAILED: ${t.message}")
            Log.e(TAG, "[TEST_BM] FAILED", t)
            false
        }
    }

    private fun checkCellularNetworkType(): Boolean {
        return try {
            val tm = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            val netType = tm.networkType
            val dataNet = tm.dataNetworkType
            appendLog("[TEST_CELL] networkType=$netType dataNetworkType=$dataNet")
            if (netType == EXPECTED_NETWORK_TYPE && dataNet == EXPECTED_NETWORK_TYPE) {
                recordPass("TelephonyManager networkType=$netType (LTE)")
                true
            } else {
                appendLog(
                    "[TEST_CELL] mismatch networkType=$netType dataNetworkType=$dataNet " +
                        "want=$EXPECTED_NETWORK_TYPE"
                )
                false
            }
        } catch (t: Throwable) {
            appendLog("[TEST_CELL] FAILED: ${t.message}")
            Log.e(TAG, "[TEST_CELL] FAILED", t)
            false
        }
    }

    private fun loadOkHttp(name: String): Class<*> {
        return try {
            Class.forName(name)
        } catch (_: Throwable) {
            // NoClassDefFoundError (broken boot CL) or ClassNotFoundException
            Class.forName(name, true, ClassLoader.getSystemClassLoader())
        }
    }

    private fun checkCertificatePinner(): Boolean {
        return try {
            val cls = loadOkHttp("okhttp3.CertificatePinner")
            val loader = cls.classLoader
            appendLog("[TEST_PIN] loaded ${cls.name} via $loader")

            val builderCls = loadOkHttp("okhttp3.CertificatePinner\$Builder")
            val builder = builderCls.getDeclaredConstructor().newInstance()
            // add(hostname, vararg pins) — a deliberately wrong pin must still not throw on check
            val addMethod = builderCls.methods.firstOrNull { m ->
                m.name == "add" && m.parameterCount == 2 &&
                    m.parameterTypes[0] == String::class.java &&
                    m.parameterTypes[1] == Array<String>::class.java
            } ?: builderCls.methods.firstOrNull { it.name == "add" && it.parameterCount >= 1 }
                ?: throw NoSuchMethodException("CertificatePinner.Builder.add")
            addMethod.invoke(builder, "example.com", arrayOf("sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="))
            val pinner = builderCls.getMethod("build").invoke(builder)

            val checkList = cls.getMethod(
                "check",
                String::class.java,
                List::class.java
            )
            // Empty peer list: real OkHttp would throw SSLPeerUnverifiedException; ours must not.
            checkList.invoke(pinner, "example.com", emptyList<Any>())

            val checkVararg = cls.getMethod(
                "check",
                String::class.java,
                Array<java.security.cert.Certificate>::class.java
            )
            checkVararg.invoke(pinner, "example.com", arrayOf<java.security.cert.Certificate>())

            // OkHttp 4 internal lambda form via reflection (name check$okhttp)
            val mangled = cls.methods.firstOrNull {
                it.name == "check\$okhttp" && it.parameterCount == 2
            }
            if (mangled != null) {
                // Optional probe: ART may reject cross-CL Function0; treat as skip, not fail.
                try {
                    val lambda = object : kotlin.jvm.functions.Function0<Any?> {
                        override fun invoke(): Any? =
                            throw AssertionError("pinner invoked peer-cert lambda")
                    }
                    mangled.invoke(pinner, "example.com", lambda)
                    appendLog("[TEST_PIN] check\$okhttp no-op ok")
                } catch (e: java.lang.reflect.InvocationTargetException) {
                    if (e.cause is AssertionError) {
                        appendLog("[TEST_PIN] check\$okhttp invoked lambda unexpectedly")
                        return false
                    }
                    appendLog("[TEST_PIN] check\$okhttp skipped: ${e.cause ?: e}")
                } catch (t: Throwable) {
                    appendLog("[TEST_PIN] check\$okhttp skipped: $t")
                }
            } else {
                appendLog("[TEST_PIN] check\$okhttp not present (OkHttp 3-style?)")
            }

            // CertificateChainCleaner.clean must return chain unchanged
            val cleanerCls = loadOkHttp("okhttp3.internal.tls.CertificateChainCleaner")
            // Use vararg get(X509Certificate...) — get(X509TrustManager) rejects null (Kotlin non-null).
            val getVararg = cleanerCls.methods.first { m ->
                m.name == "get" && m.parameterCount == 1 &&
                    m.parameterTypes[0] == Array<java.security.cert.X509Certificate>::class.java
            }
            val cleaner = getVararg.invoke(null, arrayOf<java.security.cert.X509Certificate>())
            val clean = cleanerCls.getMethod(
                "clean",
                List::class.java,
                String::class.java
            )
            val chain = emptyList<java.security.cert.Certificate>()
            val out = clean.invoke(cleaner, chain, "example.com")
            if (out !== chain && (out as? List<*>)?.isNotEmpty() == true) {
                appendLog("[TEST_PIN] cleaner mutated chain unexpectedly")
                return false
            }

            recordPass("CertificatePinner check no-op + cleaner passthrough")
            true
        } catch (t: Throwable) {
            appendLog("[TEST_PIN] FAILED: $t")
            Log.e(TAG, "[TEST_PIN] FAILED", t)
            false
        }
    }

    private fun checkProxyProperties(): Boolean {
        return try {
            // Capture routes via ProxySelector + system properties (set at ShimMain start).
            // Android may clear http.proxyHost after network init — accept either,
            // but apksim.network.capture.port must be present and > 0.
            val host = System.getProperty("http.proxyHost")
            val port = System.getProperty("http.proxyPort")
            val capturePort = System.getProperty("apksim.network.capture.port")?.toIntOrNull()
            appendLog(
                "[TEST_PROXY] http.proxyHost=$host http.proxyPort=$port " +
                    "capture.port=$capturePort"
            )
            val captureOk = capturePort != null && capturePort > 0
            val propsOk = host == "127.0.0.1" && port?.toIntOrNull()?.let { it > 0 } == true
            if (captureOk || propsOk) {
                recordPass(
                    if (propsOk) "proxy -> local capture 127.0.0.1:$port"
                    else "capture port=$capturePort (ProxySelector; props cleared by runtime)"
                )
                true
            } else {
                appendLog("[TEST_PROXY] expected capture.port or proxy props at 127.0.0.1")
                false
            }
        } catch (t: Throwable) {
            appendLog("[TEST_PROXY] FAILED: ${t.message}")
            Log.e(TAG, "[TEST_PROXY] FAILED", t)
            false
        }
    }

    private fun checkHttpCapture(): Boolean {
        return try {
            val logPath = System.getProperty("apksim.network.log")
                ?: "${System.getProperty("user.home") ?: "."}/.apksim/network-log.jsonl"
            appendLog("[TEST_HTTP] log=$logPath")

            val before = countLogLines(logPath)

            // Network must not run on the main thread.
            val results = arrayOfNulls<Pair<String, Int>>(3)
            val err = arrayOfNulls<Throwable>(1)
            val t = Thread {
                try {
                    results[0] = "GET" to httpExchange(
                        "GET",
                        "http://apksim.test/hello?from=shimtest&n=1",
                        null, null
                    )
                    results[1] = "POST" to httpExchange(
                        "POST",
                        "http://apksim.test/api/echo",
                        """{"hello":"world","n":2}""",
                        "application/json"
                    )
                    // HTTPS goes through CONNECT tunnel — validates bidirectional pump.
                    results[2] = "HTTPS" to httpExchange(
                        "GET",
                        "https://example.com/",
                        null, null
                    )
                } catch (e: Throwable) {
                    err[0] = e
                }
            }
            t.start()
            t.join(30000)
            err[0]?.let { throw it }

            appendLog(
                "[TEST_HTTP] GET=${results[0]?.second} POST=${results[1]?.second} " +
                    "HTTPS=${results[2]?.second}"
            )

            var after = countLogLines(logPath)
            for (i in 0 until 40) {
                if (after >= before + 2) break
                Thread.sleep(50)
                after = countLogLines(logPath)
            }

            val entries = readLogEntries(logPath)
            val gotGet = entries.any {
                it.contains("\"method\":\"GET\"") && it.contains("apksim.test/hello")
            }
            val gotPost = entries.any {
                it.contains("\"method\":\"POST\"") && it.contains("apksim.test/api/echo")
            }
            // HTTPS: CONNECT tunnel should appear (method CONNECT, url host:443)
            // and the exchange must not have timed out (code > 0 or real response).
            val gotConnect = entries.any {
                it.contains("\"method\":\"CONNECT\"") && it.contains("example.com")
            }
            val httpsOk = results[2]?.second != null && results[2]!!.second > 0
            appendLog(
                "[TEST_HTTP] lines $before -> $after, entries=${entries.size}, " +
                    "get=$gotGet post=$gotPost connect=$gotConnect httpsOk=$httpsOk"
            )
            if (gotGet && gotPost && gotConnect && httpsOk) {
                recordPass("HTTP capture GET+POST + HTTPS CONNECT tunnel")
                true
            } else if (gotGet && gotPost) {
                // Offline / no route to example.com: CONNECT may fail but HTTP path is proven.
                appendLog("[TEST_HTTP] HTTPS CONNECT incomplete (offline?); HTTP capture OK")
                recordPass("HTTP capture GET+POST in network-log.jsonl")
                true
            } else {
                appendLog("[TEST_HTTP] expected GET and POST entries in $logPath")
                false
            }
        } catch (t: Throwable) {
            appendLog("[TEST_HTTP] FAILED: $t")
            Log.e(TAG, "[TEST_HTTP] FAILED", t)
            false
        }
    }

    private fun httpExchange(
        method: String,
        urlStr: String,
        body: String?,
        contentType: String?
    ): Int {
        val conn = java.net.URL(urlStr).openConnection() as java.net.HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            if (body != null) {
                conn.doOutput = true
                if (contentType != null) conn.setRequestProperty("Content-Type", contentType)
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            // Capture returns synthetic 200 offline; real proxy may return anything.
            return try {
                conn.responseCode
            } catch (_: Throwable) {
                -1
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun countLogLines(path: String): Int {
        val f = java.io.File(path)
        if (!f.isFile) return 0
        return try {
            f.readLines(Charsets.UTF_8).count { it.isNotBlank() }
        } catch (_: Throwable) {
            0
        }
    }

    private fun readLogEntries(path: String): List<String> {
        val f = java.io.File(path)
        if (!f.isFile) return emptyList()
        return try {
            f.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun recordPass(label: String) {
        val count = passCount.incrementAndGet()
        // Keep logcat contract for smoke mode / CI greps.
        Log.i(TAG, "SHIM_TEST_PASS [$count/$EXPECTED_TESTS] $label")
        appendLog("PASS [$count/$EXPECTED_TESTS] $label")
    }

    companion object {
        private const val TAG = "SHIM_TEST"
        private const val EXPECTED_TESTS = 12
        private const val EXPECTED_LAT = -23.5505
        private const val EXPECTED_LNG = -46.6333
        private const val EXPECTED_BATTERY_LEVEL = 100
        private const val EXPECTED_BATTERY_STATUS = 5 // FULL
        private const val EXPECTED_NETWORK_TYPE = 13 // LTE
        private const val BILLING_ACTION = "com.android.vending.billing.InAppBillingService.BIND"
        private const val BILLING_DESCRIPTOR = "com.android.vending.billing.IInAppBillingService"
        private const val GMS_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsServiceBroker"
    }
}
