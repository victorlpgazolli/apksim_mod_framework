package com.apksim.shim

import android.os.IInterface
import android.util.Log

object ShimMain {

    private const val FAKE_SERVICES_CLASS = "com.droidsim.services.FakeServices"
    private const val SERVICE_REGISTRY_CLASS = "com.droidsim.services.ServiceRegistry"
    private const val BOOTSTRAP_CLASS = "com.droidsim.Bootstrap"

    @JvmStatic
    fun main(args: Array<String>) {
        // 0. Start local HTTP capture proxy, then point proxy system properties at it
        // (before any HTTP client init) so app traffic is logged for the desktop Network list.
        try {
            val logPath = System.getProperty("apksim.network.log")
                ?: run {
                    val home = System.getProperty("user.home") ?: "."
                    "$home/.apksim/network-log.jsonl"
                }
            val hc = Class.forName("com.apksim.controls.HookControls")
            val net = hc.getMethod("network").invoke(null)
            val netCls = net.javaClass
            val upstreamEnabled = netCls.getMethod("getEnabled").invoke(net) as Boolean
            val upstreamHost = netCls.getMethod("getHost").invoke(net) as String
            val upstreamPort = netCls.getMethod("getPort").invoke(net) as Int
            val capturePort = if (upstreamEnabled && upstreamHost.isNotBlank() && upstreamPort > 0) {
                NetworkCapture.start(logPath, upstreamHost, upstreamPort)
            } else {
                NetworkCapture.start(logPath)
            }
            hc.getMethod("applyProxySystemProperties", Int::class.javaPrimitiveType)
                .invoke(null, capturePort)
        } catch (t: Throwable) {
            Log.w(StubRegistry.TAG, "Failed to start network capture / apply proxy properties", t)
        }

        // 1. Install FakeServices
        Class.forName(FAKE_SERVICES_CLASS).getMethod("install").invoke(null)

        // 2. Load StubRegistry and log summary
        val registry = StubRegistry.load()
        Log.i(
            StubRegistry.TAG,
            "ShimMain: loaded ${registry.byAction.size} action stubs, ${registry.systemHooks.size} system hooks"
        )

        // 3. Install ActivityProxy to intercept bindService/unbindService
        ActivityProxy.install(registry)

        // 3b. Prepend okhttp-shadow.jar to the app PathClassLoader so
        // okhttp3.CertificatePinner resolves to the pin-bypass shadow for app code.
        try {
            val shadowPath = System.getProperty("apksim.okhttp.shadow")
            if (!shadowPath.isNullOrEmpty()) {
                OkHttpShadowInject.install(shadowPath)
            } else {
                Log.w(StubRegistry.TAG, "apksim.okhttp.shadow not set; okhttp shadow not injected into PathClassLoader")
            }
        } catch (t: Throwable) {
            Log.e(StubRegistry.TAG, "Failed to inject okhttp shadow", t)
        }

        // 4. Install every SystemServiceHook into ServiceRegistry
        if (registry.systemHooks.isNotEmpty()) {
            val srClass = Class.forName(SERVICE_REGISTRY_CLASS)
            val sr = srClass.getMethod("get").invoke(null)
            for (entry in registry.systemHooks) {
                try {
                    val hook = Class.forName(entry.className)
                        .getDeclaredConstructor()
                        .newInstance() as SystemServiceHook
                    val origBinder = ActivityProxy.getService(srClass, sr, entry.serviceName)
                    if (origBinder == null) {
                        Log.w(
                            StubRegistry.TAG,
                            "SystemServiceHook ${entry.className}: service '${entry.serviceName}' not found"
                        )
                        continue
                    }
                    val origDesc = origBinder.interfaceDescriptor
                    val origInterface: IInterface? = if (origDesc != null) {
                        origBinder.queryLocalInterface(origDesc)
                    } else {
                        null
                    }
                    val wrapped = hook.wrap(entry.serviceName, origBinder, origInterface)
                    if (wrapped != null) {
                        ActivityProxy.putService(srClass, sr, entry.serviceName, wrapped)
                        Log.i(
                            StubRegistry.TAG,
                            "Installed SystemServiceHook ${entry.className} on '${entry.serviceName}'"
                        )
                    }
                } catch (t: Throwable) {
                    Log.e(
                        StubRegistry.TAG,
                        "Failed to install SystemServiceHook ${entry.className} on '${entry.serviceName}'",
                        t
                    )
                }
            }
        }

        // 5. Hand off to Bootstrap
        Class.forName(BOOTSTRAP_CLASS)
            .getMethod("main", Array<String>::class.java)
            .invoke(null, args as Any)
    }
}
