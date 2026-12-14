package com.example.islandfusion

import android.content.Context
import android.os.Handler
import android.os.Looper

object FusionState {
    private val main = Handler(Looper.getMainLooper())
    private val sources = LinkedHashSet<String>()
    @Volatile var connected = false
    @Volatile var status = "尚未测试 SDK"
    @Volatile var busy = false
        private set
    private var generation = 0L
    fun prefs(c: Context) = c.getSharedPreferences("fusion_local", Context.MODE_PRIVATE)
    fun allowed(c: Context) = prefs(c).getStringSet("allowed", emptySet())?.toSet() ?: emptySet()
    fun add(c: Context, pkg: String) { if (RelayPolicy.validPackage(pkg, c.packageName)) prefs(c).edit().putStringSet("allowed", allowed(c) + pkg).apply() }
    fun remove(c: Context, pkg: String) { prefs(c).edit().putStringSet("allowed", allowed(c) - pkg).apply() }
    @Synchronized fun observe(pkg: String) { if (sources.size >= 60 && pkg !in sources) sources.remove(sources.first()); sources.add(pkg) }
    @Synchronized fun observed(): List<String> = sources.toList().sorted()
    // Publish transactions are serialized. A timeout locks new calls until a late callback or process restart.
    fun submit(c: Context, title: String, subtitle: String, source: String, progress: Int?, manual: Boolean) {
        if (busy) return
        busy = true
        val id = ++generation
        status = "正在请求 SDK…"
        main.postDelayed({ if (busy && generation == id) status = "SDK 未返回；已暂停新请求。可停止应用后重新测试。" }, 30_000)
        IslandBridge.publish(c, title, subtitle, source, progress) { message ->
            main.post {
                if (generation == id) {
                    status = if (manual) RelayPolicy.clean(message, 180) else "SDK 已返回（不代表已原生上岛）"
                    busy = false
                }
            }
        }
    }
}
