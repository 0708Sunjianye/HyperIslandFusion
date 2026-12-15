package com.example.islandfusion

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.*

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private lateinit var choices: Spinner
    private lateinit var entry: EditText
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val poll = object : Runnable { override fun run() { refreshStatus(); handler.postDelayed(this, 600) } }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun text(s: String, size: Float = 15f) = TextView(this).apply { text = s; textSize = size; setPadding(0, dp(8), 0, dp(8)) }
    private fun button(s: String, action: () -> Unit) = Button(this).apply { text = s; isAllCaps = false; setOnClickListener { action() } }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val prefs = FusionState.prefs(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(24), dp(20), dp(24)) }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(root) }
        if (Build.VERSION.SDK_INT >= 35) scroll.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars()); v.setPadding(bars.left, bars.top, bars.right, bars.bottom); insets
        }
        setContentView(scroll)
        root.addView(text("超级岛 Fusion", 28f))
        root.addView(text("0.1 alpha · 小米 14 Pro / OS 4 测试目标\n免 Root · 无 Shizuku 依赖 · 原生 SDK 实验"))
        status = text(""); root.addView(status)
        root.addView(button("检测超级岛权限") {
    Thread {
        val protocol = runCatching {
            Settings.System.getInt(
                contentResolver,
                "notification_focus_protocol",
                0
            )
        }.getOrNull()

        val focus = try {
            val args = Bundle()
            args.putString("package", packageName)
            val result = contentResolver.call(
                android.net.Uri.parse(
                    "content://miui.statusbar.notification.public"
                ),
                "canShowFocus", null, args
            )
            result?.get("canShowFocus")?.toString() ?: "未知"
        } catch (e: Exception) {
            "查询失败: ${e.javaClass.simpleName}"
        }

        runOnUiThread {
            android.app.AlertDialog.Builder(this)
                .setTitle("超级岛权限诊断")
                .setMessage(
                    "Protocol: $protocol\n" +
                    "canShowFocus: $focus"
                )
                .setPositiveButton("确定", null)
                .show()
        }
    }.start()
})
        root.addView(button("1. 授予通知发送权限") {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
            else Toast.makeText(this, "当前系统无需此运行时授权", Toast.LENGTH_SHORT).show()
        })
        root.addView(button("2. 发送原生超级岛测试（65%）") {
            if (!getSystemService(NotificationManager::class.java).areNotificationsEnabled()) Toast.makeText(this, "请先开启通知权限", Toast.LENGTH_SHORT).show()
            else if (FusionState.busy) Toast.makeText(this, "SDK 正忙或未返回", Toast.LENGTH_SHORT).show()
            else FusionState.submit(this, "Fusion 测试", "实验进度 65%", "Fusion", 65, true)
        })
        root.addView(text("请观察摄像头旁是否出现系统原生岛。普通通知不算成功。"))
        root.addView(button("3. 打开通知使用权设置") { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) })
        root.addView(text("只有测试成功后再启用自动转换。通知使用权允许本应用读取其他应用的通知，请谨慎授权。"))
        root.addView(Switch(this).apply {
            text = "启用白名单通知自动转换（默认关闭）"; isChecked = prefs.getBoolean("enabled", false)
            setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean("enabled", checked).apply() }
        })
        root.addView(Switch(this).apply {
            text = "显示通知标题或摘要（默认关闭）"; isChecked = prefs.getBoolean("details", false)
            setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean("details", checked).apply() }
        })
        root.addView(text("应用白名单", 21f))
        choices = Spinner(this); root.addView(choices)
        root.addView(button("刷新最近发过通知的应用") { refreshChoices() })
        root.addView(button("添加所选应用") {
            (choices.selectedItem as? String)?.let { if (it != EMPTY) FusionState.add(this, it) }; refreshList()
        })
        entry = EditText(this).apply { hint = "也可输入包名，例如 com.whatsapp"; isSingleLine = true }
        root.addView(entry)
        root.addView(button("添加包名") {
            val p = entry.text.toString().trim()
            if (RelayPolicy.validPackage(p, packageName)) { FusionState.add(this, p); entry.text.clear(); refreshList() }
            else Toast.makeText(this, "包名无效或为受保护的系统应用", Toast.LENGTH_SHORT).show()
        })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }; root.addView(list)
        root.addView(text("实验限制：15 秒全局限流；只尝试新建通知，不保证原生更新、自动下岛或操作按钮。原始通知保持不变。没有 AI 云端上传功能；上游 SDK 仍需独立安全审计。"))
        refreshChoices(); refreshList()
    }
    private fun refreshChoices() {
        val values = FusionState.observed().ifEmpty { listOf(EMPTY) }
        choices.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, values)
    }
    private fun refreshList() {
        list.removeAllViews()
        val values = FusionState.allowed(this).sorted()
        if (values.isEmpty()) list.addView(text("未选择任何应用"))
        values.forEach { p -> list.addView(button("移除 $p") { FusionState.remove(this, p); refreshList() }) }
    }
    private fun refreshStatus() {
        status.text = "设备：${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n通知监听：${if (FusionState.connected) "已连接" else "未连接"}\nSDK：${FusionState.status}"
    }
    override fun onResume() { super.onResume(); refreshChoices(); handler.removeCallbacks(poll); handler.post(poll) }
    override fun onPause() { handler.removeCallbacks(poll); super.onPause() }
    companion object { private const val EMPTY = "暂无，请先让目标应用发送通知" }
}
