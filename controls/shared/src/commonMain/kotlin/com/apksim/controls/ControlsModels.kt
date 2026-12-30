package com.apksim.controls

import kotlinx.serialization.Serializable

/**
 * Shared controls schema (JSON) written by the desktop Extended Controls app
 * and read by hooks inside the apksim process on each API call.
 *
 * File path: ~/.apksim/controls.json  (host HOME — injected via -Dapksim.controls.path)
 */
@Serializable
data class ControlsSnapshot(
    val location: LocationConfig = LocationConfig(),
    val battery: BatteryConfig = BatteryConfig(),
    val cellular: CellularConfig = CellularConfig(),
    val network: NetworkConfig = NetworkConfig()
)

@Serializable
data class LocationConfig(
    val enabled: Boolean = true,
    val latitude: Double = -23.5505,
    val longitude: Double = -46.6333,
    val altitude: Double = 760.0,
    val accuracy: Double = 5.0
)

@Serializable
data class BatteryConfig(
    val level: Int = 100,
    val scale: Int = 100,
    val status: Int = 5,       // BatteryManager.BATTERY_STATUS_FULL
    val health: Int = 2,       // BATTERY_HEALTH_GOOD
    val plugged: Int = 1,      // BATTERY_PLUGGED_AC
    val voltage: Int = 4350,
    val temperature: Int = 250,
    val technology: String = "Li-ion",
    val charging: Boolean = true
)

@Serializable
data class CellularConfig(
    val networkType: Int = 13,          // NETWORK_TYPE_LTE
    val dataNetworkType: Int = 13,
    val voiceNetworkType: Int = 13,
    val signalDbm: Int = -75,
    val voiceState: Int = 0,            // ServiceState.STATE_IN_SERVICE
    val dataState: Int = 2,             // TelephonyManager.DATA_CONNECTED
    val roaming: Boolean = false,
    val metered: Boolean = true,
    val operatorName: String = "Vivo",
    val operator: String = "72405",
    val simOperator: String = "72405",
    val simOperatorName: String = "Vivo"
)

@Serializable
data class NetworkConfig(
    val enabled: Boolean = false,
    val host: String = "",
    val port: Int = 0,
    val nonProxyHosts: String = "localhost|127.0.0.1|*.local"
)
