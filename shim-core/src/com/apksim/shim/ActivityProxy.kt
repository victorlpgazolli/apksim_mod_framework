package com.apksim.shim

import android.content.ComponentName
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.util.Log
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap

object ActivityProxy {

    private const val ACTIVITY_SERVICE = "activity"
    private const val IAM_CLASS = "android.app.IActivityManager"
    private const val IAM_STUB_CLASS = "android.app.IActivityManager\$Stub"
    private const val IBINDER_SESSION_CLASS = "android.app.IBinderSession"
    private const val SERVICE_REGISTRY_CLASS = "com.droidsim.services.ServiceRegistry"

    private val boundByConnection = ConcurrentHashMap<IBinder, BinderStub>()
    private val connectionsByStub = ConcurrentHashMap<BinderStub, MutableSet<IBinder>>()

    @JvmStatic
    fun install(registry: StubRegistry) {
        try {
            val srClass = Class.forName(SERVICE_REGISTRY_CLASS)
            val sr = srClass.getMethod("get").invoke(null)
            val origBinder = getService(srClass, sr, ACTIVITY_SERVICE)
            if (origBinder == null) {
                Log.w(StubRegistry.TAG, "ActivityProxy: '$ACTIVITY_SERVICE' service not found in ServiceRegistry")
                return
            }

            val iamClass = Class.forName(IAM_CLASS)
            val iamStubClass = Class.forName(IAM_STUB_CLASS)
            val origAm = iamStubClass.getMethod("asInterface", IBinder::class.java)
                .invoke(null, origBinder)

            val proxyAm = Proxy.newProxyInstance(
                iamClass.classLoader,
                arrayOf(iamClass)
            ) { _, method, args ->
                when (method.name) {
                    "bindService", "bindServiceInstance" -> {
                        if (args != null && args.size >= 5) {
                            val intent = args[2] as? Intent
                            val conn = args[4]
                            val match = registry.resolveBindStub(intent)
                            if (match != null && intent != null) {
                                val (componentName, stub) = match
                                val connBinder = (conn as? IInterface)?.asBinder()
                                if (connBinder != null) {
                                    boundByConnection[connBinder] = stub
                                    connectionsByStub
                                        .computeIfAbsent(stub) { ConcurrentHashMap.newKeySet() }
                                        .add(connBinder)
                                }
                                val serviceBinder = stub.onBind(intent)
                                invokeConnected(conn, componentName, serviceBinder)
                                Log.i(
                                    StubRegistry.TAG,
                                    "Intercepted ${method.name} -> ${componentName.flattenToShortString()}"
                                )
                                return@newProxyInstance 1
                            }
                        }
                    }

                    "unbindService" -> {
                        if (args != null && args.isNotEmpty()) {
                            val connBinder = (args[0] as? IInterface)?.asBinder()
                            if (connBinder != null) {
                                val stub = boundByConnection.remove(connBinder)
                                if (stub != null) {
                                    connectionsByStub[stub]?.remove(connBinder)
                                    stub.onUnbind()
                                    Log.i(StubRegistry.TAG, "Intercepted unbindService -> ${stub.descriptor}")
                                    return@newProxyInstance true
                                }
                            }
                        }
                    }
                }

                try {
                    method.invoke(origAm, *(args ?: emptyArray()))
                } catch (e: InvocationTargetException) {
                    throw e.cause ?: e
                }
            }

            val wrapperBinder = object : Binder() {
                override fun getInterfaceDescriptor(): String = IAM_CLASS

                override fun queryLocalInterface(descriptor: String): IInterface? {
                    if (descriptor == IAM_CLASS) {
                        return proxyAm as? IInterface
                    }
                    return super.queryLocalInterface(descriptor)
                }

                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    return origBinder.transact(code, data, reply, flags)
                }
            }

            putService(srClass, sr, ACTIVITY_SERVICE, wrapperBinder)
            Log.i(StubRegistry.TAG, "ActivityProxy installed on '$ACTIVITY_SERVICE'")
        } catch (t: Throwable) {
            Log.e(StubRegistry.TAG, "Failed to install ActivityProxy", t)
        }
    }

    private fun invokeConnected(conn: Any?, componentName: ComponentName, serviceBinder: IBinder) {
        if (conn == null) return
        val connClass = conn.javaClass
        try {
            val sessionClass = Class.forName(IBINDER_SESSION_CLASS)
            val method4 = connClass.getMethod(
                "connected",
                ComponentName::class.java,
                IBinder::class.java,
                sessionClass,
                Boolean::class.javaPrimitiveType
            )
            method4.invoke(conn, componentName, serviceBinder, null, false)
            return
        } catch (_: ClassNotFoundException) {
            // Fall through to 3-arg signature
        } catch (_: NoSuchMethodException) {
            // Fall through to 3-arg signature
        }

        val method3 = connClass.getMethod(
            "connected",
            ComponentName::class.java,
            IBinder::class.java,
            Boolean::class.javaPrimitiveType
        )
        method3.invoke(conn, componentName, serviceBinder, false)
    }

    internal fun getService(srClass: Class<*>, sr: Any?, name: String): IBinder? {
        return try {
            srClass.getMethod("get", String::class.java).invoke(sr, name) as? IBinder
        } catch (_: NoSuchMethodException) {
            srClass.getMethod("getService", String::class.java).invoke(sr, name) as? IBinder
        }
    }

    internal fun putService(srClass: Class<*>, sr: Any?, name: String, binder: IBinder) {
        srClass.getMethod("put", String::class.java, IBinder::class.java).invoke(sr, name, binder)
    }
}
