package com.apksim.hooks

import android.os.IBinder
import android.os.IInterface
import android.util.Log
import com.apksim.controls.HookControls
import com.apksim.shim.SystemService
import com.apksim.shim.SystemServiceHook

/**
 * IBatteryPropertiesRegistrar.getProperty ids:
 * 1 CHARGE_COUNTER, 2 CURRENT_NOW, 3 CURRENT_AVERAGE, 4 CAPACITY, 5 ENERGY_COUNTER, 6 STATUS
 *
 * Also wraps IBatteryStats.isCharging on "batterystats" (BatteryManager.isCharging path).
 */
@SystemService("batteryproperties")
@SystemService("batterystats")
class BatteryPropertiesHook : SystemServiceHook() {

    override fun wrap(
        serviceName: String,
        origBinder: IBinder,
        origInterface: IInterface?
    ): IBinder? {
        return if (serviceName == "batterystats") {
            wrapBatteryStats(origBinder)
        } else {
            wrapRegistrar(origBinder)
        }
    }

    private fun wrapRegistrar(origBinder: IBinder): IBinder? {
        Log.i(TAG, "Wrapping IBatteryPropertiesRegistrar")
        return wrapInterface(
            origBinder.interfaceDescriptor,
            origBinder,
            "android.os.IBatteryPropertiesRegistrar"
        ) { orig, method, args ->
            when (method.name) {
                "getProperty" -> {
                    val id = args?.getOrNull(0) as? Int ?: return@wrapInterface -1
                    val prop = args?.getOrNull(1)
                    val b = HookControls.battery()
                    val v: Long = when (id) {
                        1 -> 4000000L
                        2, 3 -> 0L
                        4 -> b.level.toLong()
                        5 -> 0L
                        6 -> b.status.toLong()
                        else -> {
                            setPropLong(prop, Long.MIN_VALUE)
                            return@wrapInterface -1
                        }
                    }
                    setPropLong(prop, v)
                    Log.i(TAG, "getProperty($id) -> $v (level=${b.level} status=${b.status})")
                    0
                }
                "isCharging" -> {
                    val b = HookControls.battery()
                    b.charging || b.status == 2
                }
                else -> invokeOrig(orig, method, args)
            }
        }
    }

    private fun wrapBatteryStats(origBinder: IBinder): IBinder? {
        Log.i(TAG, "Wrapping IBatteryStats.isCharging")
        return wrapInterface(
            origBinder.interfaceDescriptor,
            origBinder,
            "com.android.internal.app.IBatteryStats"
        ) { orig, method, args ->
            when (method.name) {
                "isCharging" -> {
                    val b = HookControls.battery()
                    val v = b.charging || b.status == 2
                    Log.i(TAG, "IBatteryStats.isCharging -> $v")
                    v
                }
                else -> invokeOrig(orig, method, args)
            }
        }
    }

    private fun invokeOrig(orig: IInterface, method: java.lang.reflect.Method, args: Array<out Any?>?): Any? {
        return try {
            method.invoke(orig, *(args ?: emptyArray()))
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw e.cause ?: e
        }
    }

    private fun setPropLong(prop: Any?, value: Long) {
        if (prop == null) return
        try {
            val m = prop.javaClass.getMethod("setLong", Long::class.javaPrimitiveType)
            m.invoke(prop, value)
        } catch (t: Throwable) {
            Log.w(TAG, "BatteryProperty.setLong failed: $t")
        }
    }

    companion object {
        private const val TAG = "BATT_HOOK"
    }
}
