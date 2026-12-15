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
        header.addView(text("0.6.1 Alpha · 原生岛实验", 12f, muted))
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
                ListenerHealth.sync(this@MainActivity)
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
        bottom.addView(button("原生岛实验") { openLab() }, LinearLayout.LayoutParams(0,-2,1f))
        bottom.addView(button("监听诊断") { diagnostics() }, LinearLayout.LayoutParams(0,-2,1f))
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
                dialog.dismiss()
                if (which == 2) chooseRoute(app)
                else {
                    prefs.edit().putString("mode:${app.pkg}", modeValues[which]).apply()
                    adapter.notifyDataSetChanged()
                }
            }.setNegativeButton("取消", null).show()
    }

    private fun chooseRoute(app: AppRow) {
        AlertDialog.Builder(this).setTitle(app.label + " · 消息通道")
            .setSingleChoiceItems(IslandLab.names.toTypedArray(),
                IslandLab.routes.indexOf(IslandLab.route(prefs, app.pkg))) { dialog, index ->
                dialog.dismiss()
                val route = IslandLab.routes[index]
                if (route == "source") {
                    prefs.edit().putString("mode:${app.pkg}","message")
                        .putString("route:${app.pkg}",route).apply()
                    adapter.notifyDataSetChanged()
                } else chooseDuration(app, route)
            }.setNegativeButton("取消",null).show()
    }

    private fun chooseDuration(app: AppRow, route: String) {
        val key = "duration:${app.pkg}"
        val options = MessageTiming.seconds.map {
            if (it == 0) "B   跟随原通知" else "A   显示 $it 秒"
        }.toTypedArray()
        val selected = MessageTiming.seconds.indexOf(MessageTiming.read(prefs, app.pkg))
        val note = text("保留原通知，可能出现第二张卡片。小米通道需系统支持，失败时不自动切换。手势由系统控制。", 14f, muted).apply {
            setPadding(dp(22), dp(16), dp(22), dp(8))
            setBackgroundColor(Color.rgb(245,247,249))
        }
        val choices = ListView(this).apply {
            choiceMode = ListView.CHOICE_MODE_SINGLE
            adapter = ArrayAdapter<String>(this@MainActivity, android.R.layout.simple_list_item_single_choice, options)
            setItemChecked(selected, true)
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(note)
            addView(choices, LinearLayout.LayoutParams(-1, -2))
        }
        AlertDialog.Builder(this)
            .setTitle(app.label + " · 消息停留时间")
            .setView(layout)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                val seconds = MessageTiming.seconds.getOrNull(choices.checkedItemPosition)
                    ?: return@setPositiveButton
                prefs.edit().putString("mode:${app.pkg}", "message")
                    .putString("route:${app.pkg}",route).putInt(key, seconds).apply()
                adapter.notifyDataSetChanged()
                Toast.makeText(this, "已保存，请确认应用开关已打开", Toast.LENGTH_SHORT).show()
            }.show()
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
            val description = if (mode(app.pkg) == "message") {
                val seconds = MessageTiming.read(prefs, app.pkg)
                val route = IslandLab.route(prefs,app.pkg)
                val label = IslandLab.names[IslandLab.routes.indexOf(route)]
                if (route == "source") label else label + if (seconds == 0) " · 跟随" else " · ${seconds}秒"
            } else modeLabels[index]
            col.addView(text(description + "  ›", 13f, accent))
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

    private fun openLab() {
        val nm = getSystemService(NotificationManager::class.java)
        AlertDialog.Builder(this).setTitle("原生岛实验 · 每次测试 2 分钟")
            .setItems(arrayOf("A   小米属性 1 · 信息展示", "B   小米属性 2 · 原版对照",
                "Android 实况", "查看时钟与 Fusion 对照", "清除自测通知")) { _, option ->
                when (option) {
                    0, 1, 2 -> sendProbe(if (option == 2) 0 else option + 1)
                    3 -> {
                        val result = getSharedPreferences("probe", MODE_PRIVATE).getString("last","暂无记录")
                        val report = "最近自测页面状态（仅 Fusion）\n$result\n\n" + IslandLab.snapshot() +
                            "\n\n-1 表示未读取到数值。Android 实况提升不代表小米岛状态。请返回桌面观察。"
                        AlertDialog.Builder(this).setTitle("原生岛对照")
                            .setMessage(report).setPositiveButton("确定",null).show()
                    }
                    4 -> nm.cancel(IslandLab.TEST)
                }
            }.setNegativeButton("关闭",null).show()
    }

    private fun sendProbe(property: Int) {
        val mi = property != 0
        if (Build.VERSION.SDK_INT < 37) return
        val nm = getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) {
            Toast.makeText(this, "请先开启通知权限", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val channel = IslandLab.channel()
            nm.createNotificationChannel(channel)
            check(nm.getNotificationChannel(channel.id)?.importance != NotificationManager.IMPORTANCE_NONE) {
                "请开启原生协议实验通知频道"
            }
            nm.cancel(IslandLab.TEST)
            val name = if (mi) "小米协议" else "Android 实况"
            val runLabel = when (property) {
                1 -> "A · 属性 1"
                2 -> "B · 属性 2"
                else -> name
            }
            val token = android.os.SystemClock.elapsedRealtimeNanos()
            val intent = Intent(this, IslandProbeActivity::class.java)
                .putExtra("testName",runLabel).putExtra("token", token)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            val action = android.app.PendingIntent.getActivity(this, 602, intent,
                android.app.PendingIntent.FLAG_CANCEL_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
            val title = "Fusion · $name"
            val body = "展开后下拉，观察测试页是否进入小窗"
            val builder = Notification.Builder(this,channel.id)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title).setContentText(body).setContentIntent(action)
                .setOngoing(true).setOnlyAlertOnce(true).setTimeoutAfter(120000L)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
            if (!mi) builder.setRequestPromotedOngoing(true).setShortCriticalText("测试")
            val notification = builder.build()
            if (mi) IslandLab.attach(notification,title,body,"测试",120,
                android.graphics.drawable.Icon.createWithResource(this,android.R.drawable.ic_dialog_info),property)
            getSharedPreferences("probe",MODE_PRIVATE).edit().putLong("token",token)
                .putString("last","$runLabel · 尚未进入测试页").apply()
            nm.notify(IslandLab.TEST,notification)
            Toast.makeText(this,"已提交 $runLabel，请返回桌面观察",Toast.LENGTH_LONG).show()
        }.onFailure { Toast.makeText(this,it.message ?: it.javaClass.simpleName,Toast.LENGTH_LONG).show() }
    }

    private fun diagnostics() {
        val nm = getSystemService(NotificationManager::class.java)
        val n = nm.activeNotifications.firstOrNull { it.id == 9002 }?.notification
        val ready = if (Build.VERSION.SDK_INT >= 37) nm.canPostPromotedNotifications() else false
        val promoted = if (Build.VERSION.SDK_INT >= 37 && n != null)
            (n.flags and Notification.FLAG_PROMOTED_ONGOING) != 0 else null
        Thread {
            val health = ListenerHealth.report(this@MainActivity)
            val protocol = runCatching { Settings.System.getInt(contentResolver,"notification_focus_protocol",0) }.getOrNull()
            val focus = runCatching {
                val args=Bundle().apply { putString("package",packageName) }
                contentResolver.call(Uri.parse("content://miui.statusbar.notification.public"),"canShowFocus",null,args)?.get("canShowFocus")
            }.getOrNull()
            main.post {
                if (!isDestroyed && !isFinishing) AlertDialog.Builder(this)
                    .setTitle("诊断")
                    .setMessage("$health\n\nAndroid ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}\nProtocol: $protocol\ncanShowFocus: $focus\nAllowed: $ready\n测试通知 Promoted: $promoted")
                    .setNeutralButton("清除测试") { _,_ -> nm.cancel(9002) }
                    .setPositiveButton("确定",null).show()
            }
        }.start()
    }

    override fun onResume() {
        super.onResume(); ListenerHealth.sync(this); loadApps(); main.removeCallbacks(tick); main.post(tick)
    }
    override fun onPause() { main.removeCallbacks(tick); super.onPause() }
    override fun onDestroy() { refreshGeneration++; main.removeCallbacksAndMessages(null); super.onDestroy() }
}


class IslandProbeActivity : Activity() {
    private lateinit var result: TextView
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (resources.displayMetrics.density * 20).toInt()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad,pad*2,pad,pad*2)
            setBackgroundColor(Color.rgb(245,247,249))
        }
        result = TextView(this).apply {
            textSize = 20f
            setTextColor(Color.rgb(19,99,115))
            gravity = Gravity.CENTER
        }
        panel.addView(result)
        panel.addView(TextView(this).apply {
            text = "若当前是小窗，请用系统手势向上收起，观察是否回到岛。全屏打开不算小窗成功。"
            setPadding(0,pad,0,pad)
            setTextColor(Color.DKGRAY)
        })
        panel.addView(Button(this).apply {
            text = "结束本次测试"
            setOnClickListener {
                if (currentTest()) getSystemService(NotificationManager::class.java).cancel(IslandLab.TEST)
                finishAndRemoveTask()
            }
        })
        setContentView(ScrollView(this).apply { addView(panel) })
    }
    private fun currentTest() = intent.getLongExtra("token",-1L) ==
        getSharedPreferences("probe",MODE_PRIVATE).getLong("token",0L)
    private fun render(multi: Boolean) {
        if (!::result.isInitialized) return
        val name = intent.getStringExtra("testName") ?: "Fusion"
        val state = if (multi) "系统报告多窗口" else "系统未报告多窗口"
        result.text = "$name\n$state"
        if (currentTest()) getSharedPreferences("probe",MODE_PRIVATE).edit()
            .putString("last","$name · $state").apply()
    }
    override fun onResume() { super.onResume(); render(isInMultiWindowMode) }
    override fun onMultiWindowModeChanged(inMultiWindowMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onMultiWindowModeChanged(inMultiWindowMode, newConfig)
        render(inMultiWindowMode)
    }
}
