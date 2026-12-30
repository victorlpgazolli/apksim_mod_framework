package com.apksim.shim

import android.content.ComponentName
import android.content.Intent
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class StubRegistry private constructor(
    val byComponent: Map<String, String>,
    val byAction: Map<String, StubEntry>,
    val systemHooks: List<HookEntry>
) {
    data class StubEntry(
        val className: String,
        val packageName: String,
        val actions: List<String>
    )

    data class HookEntry(
        val className: String,
        val serviceName: String
    )

    private val stubCache = ConcurrentHashMap<String, BinderStub>()

    fun resolveBindStub(intent: Intent?): Pair<ComponentName, BinderStub>? {
        if (intent == null) return null

        val cn = intent.component
        if (cn != null) {
            val fullKey = "${cn.packageName}/${cn.className}"
            val className = byComponent[fullKey] ?: byComponent[cn.className]
            if (className != null) {
                val stub = getOrCreateStub(className) ?: return null
                return Pair(cn, stub)
            }
        }

        val action = intent.action
        if (action != null) {
            val entry = byAction[action]
            if (entry != null) {
                val intentPkg = intent.`package`
                if (intentPkg != null && entry.packageName.isNotEmpty() && intentPkg != entry.packageName) {
                    return null
                }
                val stub = getOrCreateStub(entry.className) ?: return null
                val resolvedComponent = ComponentName(entry.packageName, entry.className)
                return Pair(resolvedComponent, stub)
            }
        }

        return null
    }

    private fun getOrCreateStub(className: String): BinderStub? {
        stubCache[className]?.let { return it }
        return try {
            val instance = Class.forName(className)
                .getDeclaredConstructor()
                .newInstance() as BinderStub
            stubCache.putIfAbsent(className, instance) ?: instance
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to instantiate BinderStub $className", t)
            null
        }
    }

    companion object {
        const val TAG = "APKSIM_SHIM"
        private const val INDEX_PROPERTY = "apksim.stubs.index"
        private const val INDEX_RESOURCE = "META-INF/apksim-stubs.json"

        @JvmStatic
        fun load(): StubRegistry {
            val jsonText = readIndexJson()
            if (jsonText == null) {
                Log.w(TAG, "No stub index found ($INDEX_PROPERTY or $INDEX_RESOURCE)")
                return StubRegistry(emptyMap(), emptyMap(), emptyList())
            }

            val root = JSONObject(jsonText)
            val byComponent = LinkedHashMap<String, String>()
            val byAction = LinkedHashMap<String, StubEntry>()
            val systemHooks = ArrayList<HookEntry>()

            val bindStubsArray = root.optJSONArray("bindStubs")
            if (bindStubsArray != null) {
                for (i in 0 until bindStubsArray.length()) {
                    val obj = bindStubsArray.getJSONObject(i)
                    val className = obj.getString("className")
                    val packageName = obj.optString("packageName", "")
                    val actionsArray = obj.optJSONArray("actions")
                    val actions = ArrayList<String>()
                    if (actionsArray != null) {
                        for (j in 0 until actionsArray.length()) {
                            actions.add(actionsArray.getString(j))
                        }
                    }
                    val entry = StubEntry(className, packageName, actions)
                    if (packageName.isNotEmpty()) {
                        byComponent["$packageName/$className"] = className
                    }
                    byComponent[className] = className
                    for (action in actions) {
                        byAction[action] = entry
                    }
                    Log.i(TAG, "Loaded bindStub: $packageName/$className actions=$actions")
                }
            }

            val hooksArray = root.optJSONArray("systemHooks")
            if (hooksArray != null) {
                for (i in 0 until hooksArray.length()) {
                    val obj = hooksArray.getJSONObject(i)
                    val className = obj.getString("className")
                    val serviceName = obj.getString("serviceName")
                    systemHooks.add(HookEntry(className, serviceName))
                    Log.i(TAG, "Loaded systemHook: service=$serviceName class=$className")
                }
            }

            Log.i(
                TAG,
                "StubRegistry ready: ${byComponent.size} component keys, ${byAction.size} actions, ${systemHooks.size} hooks"
            )
            return StubRegistry(byComponent, byAction, systemHooks)
        }

        private fun readIndexJson(): String? {
            val propPath = System.getProperty(INDEX_PROPERTY)
            if (!propPath.isNullOrEmpty()) {
                val file = File(propPath)
                if (file.isFile) {
                    Log.i(TAG, "Loading stub index from file: ${file.absolutePath}")
                    return file.readText(Charsets.UTF_8)
                }
            }
            val stream = StubRegistry::class.java.classLoader?.getResourceAsStream(INDEX_RESOURCE)
            if (stream != null) {
                Log.i(TAG, "Loading stub index from resource: $INDEX_RESOURCE")
                return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
            return null
        }
    }
}
