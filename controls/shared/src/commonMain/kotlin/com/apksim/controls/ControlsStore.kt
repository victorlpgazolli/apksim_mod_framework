package com.apksim.controls

import kotlinx.serialization.json.Json

expect object ControlsStore {
    val configPath: String
    fun load(): ControlsSnapshot
    fun save(snapshot: ControlsSnapshot)
}

object ControlsJson {
    val format = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(snapshot: ControlsSnapshot): String =
        format.encodeToString(ControlsSnapshot.serializer(), snapshot)

    fun decode(text: String): ControlsSnapshot =
        format.decodeFromString(ControlsSnapshot.serializer(), text)
}
