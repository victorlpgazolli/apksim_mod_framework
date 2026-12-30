package com.apksim.shim

import android.util.Log
import java.io.File
import java.lang.reflect.Array as ReflectArray

/**
 * Prepends apksim-okhttp-shadow.jar to the app PathClassLoader's dexElements
 * so okhttp3.CertificatePinner (and CertificateChainCleaner) resolve to the
 * pin-bypass shadow for app code — parent-first over any APK-bundled okhttp3.
 *
 * Boot-classpath prepending alone is unreliable under imageless ART; this is
 * the primary injection path for real OkHttp apps.
 */
object OkHttpShadowInject {
    private const val TAG = "APKSIM_SHIM"
    @Volatile
    private var injected = false

    @JvmStatic
    fun install(shadowPath: String?) {
        Log.i(TAG, "OkHttpShadowInject.install path=$shadowPath injected=$injected")
        if (injected) return
        if (shadowPath.isNullOrEmpty() || !File(shadowPath).exists()) {
            Log.w(TAG, "OkHttpShadowInject: shadow missing at '$shadowPath'")
            return
        }
        try {
            val cl = resolveAppClassLoader()
            if (cl == null) {
                // ActivityThread.mBoundApplication not ready yet (ShimMain runs before bindApplication).
                // Retry on a short background loop until the app PathClassLoader exists.
                if (retryScheduled) return
                retryScheduled = true
                val t = Thread {
                    for (i in 0 until 50) {
                        if (injected) return@Thread
                        try {
                            val c = resolveAppClassLoader()
                            if (c != null && injectInto(c, shadowPath)) {
                                injected = true
                                Log.i(TAG, "OkHttpShadowInject: prepended shadow (retry $i) to ${c.javaClass.name}")
                                return@Thread
                            }
                        } catch (_: Throwable) {
                        }
                        try {
                            Thread.sleep(50)
                        } catch (_: InterruptedException) {
                            return@Thread
                        }
                    }
                    Log.w(TAG, "OkHttpShadowInject: gave up after retries")
                }
                t.isDaemon = true
                t.name = "okhttp-shadow-inject"
                t.start()
                return
            }
            if (injectInto(cl, shadowPath)) {
                injected = true
                Log.i(TAG, "OkHttpShadowInject: prepended shadow to ${cl.javaClass.name} parent=${cl.parent}")
            } else {
                Log.w(TAG, "OkHttpShadowInject: no pathList patched on $cl")
            }
        } catch (t: Throwable) {
            Log.e(TAG, "OkHttpShadowInject failed", t)
        }
    }

    @Volatile
    private var retryScheduled = false

    @JvmStatic
    fun isInjected(): Boolean = injected

    private fun resolveAppClassLoader(): ClassLoader? {
        try {
            val atClass = Class.forName("android.app.ActivityThread")
            val current = atClass.getMethod("currentActivityThread").invoke(null) ?: return null
            val mBoundField = atClass.getDeclaredField("mBoundApplication").apply { isAccessible = true }
            val mBound = mBoundField.get(current) ?: return null
            val infoField = mBound.javaClass.getDeclaredField("info").apply { isAccessible = true }
            val info = infoField.get(mBound) ?: return null
            // LoadedApk may use mClassLoader or getClassLoader()
            try {
                val clField = info.javaClass.getDeclaredField("mClassLoader").apply { isAccessible = true }
                (clField.get(info) as? ClassLoader)?.let { return it }
            } catch (_: NoSuchFieldException) {
            }
            try {
                val m = info.javaClass.getMethod("getClassLoader")
                (m.invoke(info) as? ClassLoader)?.let { return it }
            } catch (_: Throwable) {
            }
        } catch (_: Throwable) {
        }
        // Fallback: the classloader that loaded this shim (system PathClassLoader)
        // is NOT the app CL — only use context CL if it differs and looks like PathClassLoader.
        try {
            val ctx = Thread.currentThread().contextClassLoader
            if (ctx != null && ctx.javaClass.name.contains("PathClassLoader")) {
                // Prefer ActivityThread's application one; context may be system CL.
            }
        } catch (_: Throwable) {
        }
        return null
    }

    private fun injectInto(cl: ClassLoader, shadowPath: String): Boolean {
        var cur: ClassLoader? = cl
        var hops = 0
        while (cur != null && hops < 8) {
            if (tryInjectOne(cur, shadowPath)) return true
            cur = cur.parent
            hops++
        }
        return false
    }

    private fun findField(cls: Class<*>, name: String): java.lang.reflect.Field? {
        var c: Class<*>? = cls
        while (c != null) {
            try {
                return c.getDeclaredField(name).apply { isAccessible = true }
            } catch (_: NoSuchFieldException) {
                c = c.superclass
            }
        }
        return null
    }

    private fun tryInjectOne(cl: ClassLoader, shadowPath: String): Boolean {
        val pathListField = findField(cl.javaClass, "pathList") ?: return false
        val pathList = pathListField.get(cl) ?: return false
        val elementsField = findField(pathList.javaClass, "dexElements") ?: return false
        val oldElements = elementsField.get(pathList) ?: return false

        val oldLen = ReflectArray.getLength(oldElements)
        for (i in 0 until oldLen) {
            val e = ReflectArray.get(oldElements, i) ?: continue
            val path = try {
                findField(e.javaClass, "path")?.get(e)?.toString()
            } catch (_: Throwable) {
                null
            }
            if (path != null && path.contains("apksim-okhttp-shadow")) return true
        }

        val newElement = makeElement(cl, shadowPath) ?: run {
            Log.w(TAG, "OkHttpShadowInject: could not construct Element for $shadowPath")
            return false
        }

        val componentType = oldElements.javaClass.componentType
        val newElements = ReflectArray.newInstance(componentType, oldLen + 1)
        ReflectArray.set(newElements, 0, newElement)
        for (i in 0 until oldLen) {
            ReflectArray.set(newElements, i + 1, ReflectArray.get(oldElements, i))
        }
        elementsField.set(pathList, newElements)
        return true
    }

    private fun makeElement(cl: ClassLoader, path: String): Any? {
        val file = File(path)
        val elementClass = Class.forName("dalvik.system.BaseDexClassLoader\$Element")
        var dexFile: Any? = null
        try {
            val dexFileClass = Class.forName("dalvik.system.DexFile")
            dexFile = dexFileClass.getConstructor(String::class.java).newInstance(path)
        } catch (_: Throwable) {
            try {
                val dexFileClass = Class.forName("dalvik.system.DexFile")
                dexFile = dexFileClass.getMethod(
                    "loadDex",
                    String::class.java,
                    String::class.java,
                    Int::class.javaPrimitiveType
                ).invoke(null, path, "$path.odex", 0)
            } catch (_: Throwable) {
            }
        }

        for (ctor in elementClass.declaredConstructors.sortedByDescending { it.parameterCount }) {
            try {
                ctor.isAccessible = true
                val params = ctor.parameterTypes
                val args = arrayOfNulls<Any>(params.size)
                var ok = true
                for (i in params.indices) {
                    val p = params[i]
                    args[i] = when {
                        p == File::class.java -> file
                        p == Boolean::class.javaPrimitiveType || p == Boolean::class.java -> false
                        p == ClassLoader::class.java -> cl
                        p.name == "dalvik.system.DexFile" -> dexFile ?: run { ok = false; null }
                        p == Array<String>::class.java -> arrayOf(path)
                        p.name == "java.util.List" || p.name == "java.util.Collection" ->
                            java.util.Collections.singletonList(file)
                        else -> {
                            ok = false
                            null
                        }
                    }
                    if (!ok) break
                }
                if (!ok || args.contains(null) && params.any { it == File::class.java || it == ClassLoader::class.java }) {
                    // allow null only for optional trailing params we intentionally skip
                    if (!ok) continue
                }
                // Require File and DexFile (if in signature) to be non-null
                val needsFile = params.contains(File::class.java)
                val needsDex = params.any { it.name == "dalvik.system.DexFile" }
                if (needsFile && args[params.indexOf(File::class.java)] == null) continue
                if (needsDex && dexFile == null) continue

                val e = ctor.newInstance(*args)
                try {
                    findField(elementClass, "path")?.set(e, file)
                } catch (_: Throwable) {
                }
                return e
            } catch (_: Throwable) {
            }
        }
        return null
    }
}
