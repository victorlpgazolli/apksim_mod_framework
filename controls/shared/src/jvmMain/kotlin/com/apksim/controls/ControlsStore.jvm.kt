package com.apksim.controls

import java.io.File

actual object ControlsStore {
    actual val configPath: String
        get() {
            val prop = System.getProperty("apksim.controls.path")
            if (!prop.isNullOrBlank()) return prop
            val env = System.getenv("APKSIM_CONTROLS")
            if (!env.isNullOrBlank()) return env
            val home = System.getProperty("user.home") ?: "."
            return File(home, ".apksim/controls.json").absolutePath
        }

    actual fun load(): ControlsSnapshot {
        val f = File(configPath)
        if (!f.isFile) return ControlsSnapshot()
        return try {
            ControlsJson.decode(f.readText(Charsets.UTF_8))
        } catch (_: Throwable) {
            ControlsSnapshot()
        }
    }

    actual fun save(snapshot: ControlsSnapshot) {
        val f = File(configPath)
        f.parentFile?.mkdirs()
        f.writeText(ControlsJson.encode(snapshot), Charsets.UTF_8)
    }
}
