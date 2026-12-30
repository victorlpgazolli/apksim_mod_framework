package com.apksim.hooks

import android.content.Intent
import android.os.IBinder
import android.os.IInterface
import android.util.Log
import com.apksim.controls.HookControls
import com.apksim.shim.SystemService
import com.apksim.shim.SystemServiceHook
import java.lang.reflect.InvocationTargetException

/**
 * Rewrites sticky BATTERY_CHANGED returned by IActivityManager.registerReceiver*
 * so apps see the level/status from controls.json on every registration.
 *
 * Runs alongside ActivityProxy (which handles bindService). ShimMain installs
 * ActivityProxy first, then system hooks — this wraps the already-proxied
 * activity binder and only touches registerReceiver* return values.
 */
@SystemService("activity")
class BatteryStickyHook : SystemServiceHook() {

    override fun wrap(
        serviceName: String,
        origBinder: IBinder,
        origInterface: IInterface?
    ): IBinder? {
        Log.i(TAG, "Wrapping IActivityManager for sticky battery")
        return wrapInterface(
            origBinder.interfaceDescriptor,
            origBinder,
            "android.app.IActivityManager"
        ) { orig, method, args ->
            val result = try {
                method.invoke(orig, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            }
            if (result is Intent && result.action == Intent.ACTION_BATTERY_CHANGED) {
                applyBatteryExtras(result)
                Log.i(TAG, "Rewrote sticky BATTERY_CHANGED level=${result.getIntExtra("level", -1)}")
            }
            result
        }
    }

    private fun applyBatteryExtras(intent: Intent) {
        val b = HookControls.battery()
        intent.putExtra("status", b.status)
        intent.putExtra("health", b.health)
        intent.putExtra("present", true)
        intent.putExtra("level", b.level)
        intent.putExtra("battery_low", b.level <= 15)
        intent.putExtra("scale", b.scale)
        intent.putExtra("icon-small", 0)
        intent.putExtra("plugged", b.plugged)
        intent.putExtra("voltage", b.voltage)
        intent.putExtra("temperature", b.temperature)
        intent.putExtra("technology", b.technology)
        intent.putExtra("invalid_charger", 0)
        intent.putExtra("max_charging_current", 0)
        intent.putExtra("max_charging_voltage", 0)
        intent.putExtra("charge_counter", 4000000)
        intent.putExtra("android.os.extra.CYCLE_COUNT", 0)
        intent.putExtra(
            "android.os.extra.CHARGING_STATUS",
            if (b.charging || b.status == 2) 1 else 0
        )
    }

    companion object {
        private const val TAG = "BATT_STICKY"
    }
}
