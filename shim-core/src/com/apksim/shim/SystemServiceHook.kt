package com.apksim.shim

import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.util.Log
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

abstract class SystemServiceHook {

    abstract fun wrap(
        serviceName: String,
        origBinder: IBinder,
        origInterface: IInterface?
    ): IBinder?

    protected fun wrapInterface(
        descriptor: String?,
        origBinder: IBinder,
        ifaceClassName: String,
        handler: (orig: IInterface, method: Method, args: Array<out Any?>?) -> Any?
    ): IBinder? {
        return try {
            val ifaceClass = Class.forName(ifaceClassName)
            val stubClass = Class.forName("$ifaceClassName\$Stub")
            val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
            val orig = asInterface.invoke(null, origBinder) as? IInterface ?: return null
            val effectiveDescriptor = descriptor ?: origBinder.interfaceDescriptor

            val proxyRef = arrayOfNulls<IInterface>(1)
            val proxy = Proxy.newProxyInstance(
                ifaceClass.classLoader,
                arrayOf(ifaceClass)
            ) { _, method, args ->
                try {
                    handler(orig, method, args)
                } catch (e: InvocationTargetException) {
                    throw e.cause ?: e
                }
            } as IInterface
            proxyRef[0] = proxy

            object : Binder() {
                override fun getInterfaceDescriptor(): String? = effectiveDescriptor

                override fun queryLocalInterface(desc: String): IInterface? {
                    if (effectiveDescriptor != null && desc == effectiveDescriptor) {
                        return proxyRef[0]
                    }
                    return super.queryLocalInterface(desc)
                }

                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    return origBinder.transact(code, data, reply, flags)
                }
            }
        } catch (t: Throwable) {
            Log.e(StubRegistry.TAG, "Failed to wrap interface $ifaceClassName", t)
            null
        }
    }
}
