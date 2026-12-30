package com.apksim.controls

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class CapturedRequest(
    val id: Long = 0,
    val ts: Long = 0,
    val method: String = "",
    val url: String = "",
    val size: Int = 0,
    val raw: String = ""
)

object NetworkLog {
    val format = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    val path: String
        get() {
            val prop = System.getProperty("apksim.network.log")
            if (!prop.isNullOrBlank()) return prop
            val env = System.getenv("APKSIM_NETWORK_LOG")
            if (!env.isNullOrBlank()) return env
            val home = System.getProperty("user.home") ?: "."
            return File(home, ".apksim/network-log.jsonl").absolutePath
        }

    fun load(): List<CapturedRequest> {
        val f = File(path)
        if (!f.isFile) return emptyList()
        return try {
            f.readLines(Charsets.UTF_8)
                .mapNotNull { line ->
                    if (line.isBlank()) return@mapNotNull null
                    try {
                        format.decodeFromString(CapturedRequest.serializer(), line)
                    } catch (_: Throwable) {
                        null
                    }
                }
                .asReversed()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun clear() {
        try {
            File(path).writeText("", Charsets.UTF_8)
        } catch (_: Throwable) {
        }
    }
}
