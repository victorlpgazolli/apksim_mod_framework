package com.apksim.hooks

import android.location.Location
import android.os.IBinder
import android.os.IInterface
import android.os.SystemClock
import android.util.Log
import com.apksim.controls.HookControls
import com.apksim.shim.SystemService
import com.apksim.shim.SystemServiceHook
import java.lang.reflect.InvocationTargetException

@SystemService("location")
class FixedLocationHook : SystemServiceHook() {

    override fun wrap(
        serviceName: String,
        origBinder: IBinder,
        origInterface: IInterface?
    ): IBinder? {
        val cfg = HookControls.location()
        Log.i(TAG, "Wrapping ILocationManager -> fixed (${cfg.latitude}, ${cfg.longitude})")
        return wrapInterface(
            origBinder.interfaceDescriptor,
            origBinder,
            "android.location.ILocationManager"
        ) { orig, method, args ->
            when (method.name) {
                "getLastLocation" -> {
                    val provider = args?.getOrNull(0) as? String
                    val c = HookControls.location()
                    Log.i(TAG, "getLastLocation($provider) -> (${c.latitude}, ${c.longitude})")
                    buildFixedLocation(provider ?: "gps", c)
                }
                "isProviderEnabledForUser" -> true
                "isLocationEnabledForUser" -> HookControls.location().enabled
                "isAdasGnssLocationEnabledForUser" -> false
                "hasProvider" -> true
                else -> {
                    try {
                        method.invoke(orig, *(args ?: emptyArray()))
                    } catch (e: InvocationTargetException) {
                        throw e.cause ?: e
                    }
                }
            }
        }
    }

    private fun buildFixedLocation(provider: String, cfg: HookControls.LocationCfg): Location {
        val loc = Location(provider)
        loc.latitude = cfg.latitude
        loc.longitude = cfg.longitude
        loc.altitude = cfg.altitude
        loc.accuracy = cfg.accuracy
        loc.speed = 0f
        loc.time = System.currentTimeMillis()
        loc.elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        loc.provider = provider
        return loc
    }

    companion object {
        private const val TAG = "FIXED_LOC"
    }
}
