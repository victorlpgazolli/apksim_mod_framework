package com.apksim.hooks

import android.os.IBinder
import android.os.IInterface
import android.util.Log
import com.apksim.shim.SystemService
import com.apksim.shim.SystemServiceHook
import java.lang.reflect.InvocationTargetException

@SystemService("package")
class PackageLogHook : SystemServiceHook() {
    override fun wrap(
        serviceName: String,
        origBinder: IBinder,
        origInterface: IInterface?
    ): IBinder? {
        return wrapInterface(
            origBinder.interfaceDescriptor,
            origBinder,
            "android.content.pm.IPackageManager"
        ) { orig, method, args ->
            if (method.name == "getPackageInfo" && args != null && args.isNotEmpty()) {
                val pkg = args[0]
                if (pkg == "com.android.vending" || pkg == "com.google.android.gms") {
                    Log.i("PKG_HOOK", "Intercepted IPackageManager.getPackageInfo($pkg)")
                }
            }
            try {
                method.invoke(orig, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            }
        }
    }
}
