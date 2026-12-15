package com.example.islandfusion

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.*
import java.text.Collator

class MainActivity : Activity() {
    private data class AppRow(val pkg: String, val label: String)
    private lateinit var adapter: AppAdapter
    private lateinit var status: TextView
    private lateinit var summary: TextView
    private lateinit var filter: EditText
    private lateinit var global: Switch
    private var apps = listOf<AppRow>()
    private var enabledOnly = false
    private var refreshGeneration = 0
    private val main = Handler(Looper.getMainLooper())
    private val prefs get() = FusionState.prefs(this)
    private val ink = Color.rgb(28, 38, 48)
    private val muted = Color.rgb(87, 100, 113)
    private val accent = Color.rgb(19, 99, 115)
    private val tick = object : Runnable {
        override fun run() {
            val nm = getSystemService(NotificationManager::class.java)
            val live = if (Build.VERSION.SDK_INT >= 37) runCatching {
                nm.canPostPromotedNotifications()
            }.getOrDefault(false) else false
            status.text = "通知监听：${if (FusionState.connected) "已连接" else "未连接"} · 实况权限：${if (live) "可用" else "未开启"}\n${FusionState.status}"
            summary.text = "已开启 ${FusionState.allowed(this@MainActivity).size} 个应用"
            updateGlobal()
            main.postDelayed(this, 1000)
        }
    }

    private fun dp(n: Int) = (resources.displayMetrics.density * n + 0.5f).toInt()
    private fun text(s: String, sp: Float = 14f, color: Int = ink) = TextView(this).apply {
        text = s; textSize = sp; setTextColor(color)
    }
    private fun bg(color: Int, radius: Int = 16) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }
    private fun button(s: String, action: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; setOnClickListener { action() }
    }
    private fun paddedRow() = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 249))
        }
        if (Build.VERSION.SDK_INT >= 35) root.setOnApplyWindowInsetsListener { v, insets ->
            val b = insets.getInsets(WindowInsets.Type.systemBars())
            v.setPadding(b.left, b.top, b.right, b.bottom); insets
        }
        setContentView(root)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(18), dp(20), dp(8))
        }
        root.addView(header)
        header.addView(text("超级岛 Fusion", 26f).apply { setTypeface(null, Typeface.BOLD) })
        header.addView(text("0.3.1 Alpha · Android 实况通知", 12f, muted))
        status = text("", 13f, muted).apply { setPadding(0, dp(8), 0, dp(4)) }
        header.addView(status)
        val permissionRow = paddedRow()
        permissionRow.addView(button("通知权限") {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        permissionRow.addView(button("通知使用权") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(permissionRow)
        global = Switch(this).apply {
            text = "启用自动上岛"; textSize = 16f
            isChecked = prefs.getBoolean("enabled", false)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("enabled", checked).apply()
            }
        }
        header.addView(global)
        header.addView(Switch(this).apply {
            text = "允许展示消息内容（含岛摘要）"
            isChecked = prefs.getBoolean("details", false)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("details", checked).apply()
            }
        })
        filter = EditText(this).apply {
            hint = "搜索应用名称"; isSingleLine = true
            setTextSize(15f); setPadding(dp(14), dp(10), dp(14), dp(10))
            background = bg(Color.WHITE, 12)
        }
        header.addView(filter, LinearLayout.LayoutParams(-1, dp(46)))
        filter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { applyFilter() }
            override fun afterTextChanged(s: Editable?) {}
        })
        val tools = paddedRow()
        summary = text("已开启 0 个应用", 14f, accent)
        tools.addView(summary, LinearLayout.LayoutParams(0,-2,1f))
        tools.addView(button("刷新") { loadApps() })
        tools.addView(button("全部 / 已开启") {
            enabledOnly = !enabledOnly
            applyFilter()
            Toast.makeText(this, if (enabledOnly) "仅显示已开启应用" else "显示全部应用", Toast.LENGTH_SHORT).show()
        })
        header.addView(tools)
        adapter = AppAdapter()
        val list = ListView(this).apply {
            adapter = this@MainActivity.adapter
            dividerHeight = dp(1)
            setPadding(dp(12), 0, dp(12), 0)
        }
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        val bottom = paddedRow().apply { setPadding(dp(12),0,dp(12),0) }
        bottom.addView(button("测试超级岛") { testLive() }, LinearLayout.LayoutParams(0,-2,1f))
        bottom.addView(button("诊断 / 清除测试") { diagnostics() }, LinearLayout.LayoutParams(0,-2,1f))
        root.addView(bottom)
    }

    private fun updateGlobal() {
        val on = prefs.getBoolean("enabled", false)
        if (global.isChecked != on) global.isChecked = on
    }

    private fun loadApps() {
        val generation = ++refreshGeneration
        Thread {
            val result = linkedMapOf<String, AppRow>()
            val pm = packageManager
            val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            runCatching { pm.queryIntentActivities(launch, 0) }.getOrDefault(emptyList()).forEach {
                val pkg = it.activityInfo.packageName
                if (RelayPolicy.validPackage(pkg, packageName)) {
                    val label = runCatching { it.loadLabel(pm).toString() }.getOrDefault(pkg)
                    result[pkg] = AppRow(pkg, label)
                }
            }
            (FusionState.observed() + FusionState.allowed(this)).forEach { pkg ->
                if (pkg !in result && RelayPolicy.validPackage(pkg, packageName)) {
                    val label = runCatching {
                        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                    }.getOrElse {
                        when (pkg) {
                            "com.android.providers.downloads" -> "系统下载管理器"
                            "com.android.providers.downloads.ui" -> "下载管理"
                            else -> "通知来源 · " + pkg.substringAfterLast('.')
                        }
                    }
                    result[pkg] = AppRow(pkg, label)
                }
            }
            val collator = Collator.getInstance()
            val sorted = result.values.sortedWith { a,b -> collator.compare(a.label,b.label) }
            main.post {
                if (!isDestroyed && generation == refreshGeneration) {
                    apps = sorted; applyFilter()
                }
            }
        }.start()
    }

    private fun applyFilter() {
        if (!::adapter.isInitialized) return
        val q = filter.text.toString().trim()
        val allowed = FusionState.allowed(this)
        adapter.rows = apps.filter {
            (!enabledOnly || it.pkg in allowed) &&
            (it.label.contains(q, true) || it.pkg.contains(q, true))
        }.sortedByDescending { it.pkg in allowed }
        adapter.notifyDataSetChanged()
    }

    private val modeLabels = listOf("下载 / 进度", "持续服务", "消息提醒（实验）")
    private val modeValues = listOf("progress", "ongoing", "message")
    private fun mode(pkg: String) = prefs.getString("mode:$pkg", "progress") ?: "progress"

    private fun chooseMode(app: AppRow) {
        val current = modeValues.indexOf(mode(app.pkg)).coerceAtLeast(0)
        AlertDialog.Builder(this).setTitle(app.label + " · 上岛模式")
            .setSingleChoiceItems(modeLabels.toTypedArray(), current) { dialog, which ->
                if (which == 2) {
                    dialog.dismiss()
                    AlertDialog.Builder(this)
                        .setTitle("开启实验性消息岛？")
                        .setMessage("普通聊天不属于 Android 推荐的实况场景，系统可能拒绝显示。仅针对本应用已发出的通知，短时展示 5 秒。关闭详细内容时仅显示新消息。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("开启") { _, _ ->
                            prefs.edit().putString("mode:${app.pkg}", "message").apply()
                            adapter.notifyDataSetChanged()
                        }.show()
                } else {
                    prefs.edit().putString("mode:${app.pkg}", modeValues[which]).apply()
                    dialog.dismiss(); adapter.notifyDataSetChanged()
                }
            }.setNeutralButton("原通知设置") { _,_ ->
                chooseOriginalNotification(app)
            }.setNegativeButton("取消", null).show()
    }

    private fun chooseOriginalNotification(app: AppRow) {
        if(mode(app.pkg) != "message") {
            Toast.makeText(this,"此设置仅适用于消息模式",Toast.LENGTH_SHORT).show(); return
        }
        val key = "dismiss_source:${app.pkg}"
        val selected = if(prefs.getBoolean(key,false)) 1 else 0
        AlertDialog.Builder(this)
            .setTitle(app.label + " · 原通知")
            .setSingleChoiceItems(arrayOf("保留原通知（推荐）","上岛后清除原通知（实验）"), selected) { d,i ->
                d.dismiss()
                if(i==0) {
                    prefs.edit().putBoolean(key,false).apply(); adapter.notifyDataSetChanged()
                } else {
                    AlertDialog.Builder(this).setTitle("确认清除原通知？")
                        .setMessage("只在系统确认提升实况通知后尝试清除该应用原消息通知。原通知无法恢复；岛约 5 秒后消失，通知栏可能不再保留该消息。原应用聊天记录不由 Fusion 删除，但未读角标或提示可能受影响。原横幅可能先出现。")
                        .setNegativeButton("取消",null)
                        .setPositiveButton("确认启用") { _,_ ->
                            prefs.edit().putBoolean(key,true).apply(); adapter.notifyDataSetChanged()
                        }.show()
                }
            }.setNegativeButton("取消",null).show()
    }

    private inner class AppAdapter : BaseAdapter() {
        var rows = listOf<AppRow>()
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val app = getItem(position)
            val row = paddedRow().apply {
                setPadding(dp(12),dp(10),dp(8),dp(10)); background = bg(Color.WHITE,12)
            }
            val icon = ImageView(this@MainActivity).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageDrawable(runCatching { packageManager.getApplicationIcon(app.pkg) }
                    .getOrElse { packageManager.defaultActivityIcon })
                contentDescription = app.label
            }
            row.addView(icon, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) })
            val col = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            col.addView(text(app.label, 16f).apply { setTypeface(null,Typeface.BOLD); maxLines = 1 })
            val index = modeValues.indexOf(mode(app.pkg)).coerceAtLeast(0)
            val original = if(mode(app.pkg) == "message") {
                if(prefs.getBoolean("dismiss_source:${app.pkg}",false)) " · 清除原通知" else " · 保留原通知"
            } else ""
            col.addView(text(modeLabels[index] + original + "  ›", 13f, accent))
            row.addView(col, LinearLayout.LayoutParams(0,-2,1f))
            col.setOnClickListener { chooseMode(app) }
            icon.setOnClickListener { chooseMode(app) }
            row.addView(Switch(this@MainActivity).apply {
                contentDescription = app.label + "上岛开关"
                isChecked = app.pkg in FusionState.allowed(this@MainActivity)
                setOnCheckedChangeListener { _, checked ->
                    if (checked) FusionState.add(this@MainActivity, app.pkg)
                    else FusionState.remove(this@MainActivity, app.pkg)
                    summary.text = "已开启 ${FusionState.allowed(this@MainActivity).size} 个应用"
                    if (enabledOnly && !checked) main.post { applyFilter() }
                }
            }, LinearLayout.LayoutParams(-2,-2))
            return row
        }
    }

    private fun testLive() {
        if (Build.VERSION.SDK_INT < 37) return
        val nm = getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) {
            Toast.makeText(this, "请先开启通知权限", Toast.LENGTH_SHORT).show(); return
        }
        runCatching {
            nm.createNotificationChannel(NotificationChannel("fusion_live_updates","Android 实况通知",NotificationManager.IMPORTANCE_HIGH))
            val n = Notification.Builder(this,"fusion_live_updates")
                .setSmallIcon(android.R.drawable.ic_popup_sync)
                .setContentTitle("Fusion 测试")
                .setContentText("实验进度 65%")
                .setOngoing(true).setOnlyAlertOnce(true)
                .setRequestPromotedOngoing(true).setShortCriticalText("65%")
                .setProgress(100,65,false).setTimeoutAfter(120000L).build()
            nm.notify(9002,n)
            Toast.makeText(this,"已发送，请返回桌面查看",Toast.LENGTH_SHORT).show()
        }.onFailure { Toast.makeText(this,it.javaClass.simpleName,Toast.LENGTH_LONG).show() }
    }

    private fun diagnostics() {
        val nm = getSystemService(NotificationManager::class.java)
        val n = nm.activeNotifications.firstOrNull { it.id == 9002 }?.notification
        val ready = if (Build.VERSION.SDK_INT >= 37) nm.canPostPromotedNotifications() else false
        val promoted = if (Build.VERSION.SDK_INT >= 37 && n != null)
            (n.flags and Notification.FLAG_PROMOTED_ONGOING) != 0 else null
        Thread {
            val protocol = runCatching { Settings.System.getInt(contentResolver,"notification_focus_protocol",0) }.getOrNull()
            val focus = runCatching {
                val args=Bundle().apply { putString("package",packageName) }
                contentResolver.call(Uri.parse("content://miui.statusbar.notification.public"),"canShowFocus",null,args)?.get("canShowFocus")
            }.getOrNull()
            main.post {
                if (!isDestroyed && !isFinishing) AlertDialog.Builder(this)
                    .setTitle("诊断")
                    .setMessage("Android ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}\nProtocol: $protocol\ncanShowFocus: $focus\nAllowed: $ready\n测试通知 Promoted: $promoted")
                    .setNeutralButton("清除测试") { _,_ -> nm.cancel(9002) }
                    .setPositiveButton("确定",null).show()
            }
        }.start()
    }

    override fun onResume() {
        super.onResume(); loadApps(); main.removeCallbacks(tick); main.post(tick)
    }
    override fun onPause() { main.removeCallbacks(tick); super.onPause() }
    override fun onDestroy() { refreshGeneration++; main.removeCallbacksAndMessages(null); super.onDestroy() }
}
