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
    private lateinit var windowCheck: WindowCheck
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
        windowCheck = WindowCheck(this)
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
        header.addView(text("0.7.1 · Shizuku 小窗测试", 12f, muted))
        header.addView(text("微信窗口测试独立于上岛，无需开启通知监听", 12f, muted))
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
        bottom.addView(button("微信小窗") { windowCheck.show() }, LinearLayout.LayoutParams(0,-2,1f))
        bottom.addView(button("旧版实验") { openLab() }, LinearLayout.LayoutParams(0,-2,1f))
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

    private val modeLabels = listOf("下载 / 进度", "持续服务", "消息提醒（实验）", "自动识别任务", "仅原通知（不上岛）")
    private val modeValues = listOf("progress", "ongoing", "message", "auto", "source")
    private fun mode(pkg: String) = prefs.getString("mode:$pkg", "progress") ?: "progress"

    private fun appSettings(app: AppRow) {
        val privacy = if (prefs.getBoolean("privacy:${app.pkg}", false)) "隐藏内容" else "跟随全局"
        val rate = IntegrationPolicy.progressInterval(prefs,app.pkg)
        AlertDialog.Builder(this).setTitle(app.label + " · 独立设置")
            .setItems(arrayOf("上岛模式", "消息隐私 · $privacy", "进度刷新 · ${rate}ms",
                "原通知权限与入口诊断", "打开系统通知设置")) { _, choice ->
                when (choice) {
                    0 -> chooseMode(app)
                    1 -> AlertDialog.Builder(this).setTitle("消息隐私")
                        .setSingleChoiceItems(arrayOf("跟随全局隐私设置", "始终隐藏此应用内容"),
                            if (prefs.getBoolean("privacy:${app.pkg}",false)) 1 else 0) { d, which ->
                            prefs.edit().putBoolean("privacy:${app.pkg}", which == 1).apply()
                            d.dismiss(); adapter.notifyDataSetChanged()
                        }.setNegativeButton("取消",null).show()
                    2 -> AlertDialog.Builder(this).setTitle("进度刷新间隔（系统仍可能限速）")
                        .setSingleChoiceItems(arrayOf("快速 · 350ms", "均衡 · 700ms", "省电 · 1500ms"),
                            IntegrationPolicy.intervals.indexOf(rate)) { d, which ->
                            prefs.edit().putInt("rate:${app.pkg}",IntegrationPolicy.intervals[which].toInt()).apply()
                            d.dismiss(); adapter.notifyDataSetChanged()
                        }.setNegativeButton("取消",null).show()
                    3 -> {
                        val manager = getSystemService(NotificationManager::class.java)
                        val delegate = runCatching { manager.canNotifyAsPackage(app.pkg) }.getOrNull()
                        val report = "原应用通知始终保留。\n通知代理授权：${delegate ?: "未知"}\n" +
                            "未授权时不能替原应用发布或修改通知。\n" +
                            "原生下拉和回岛仍未验证；实况岛不能代表小米协议鉴权。"
                        AlertDialog.Builder(this).setTitle(app.label).setMessage(report)
                            .setPositiveButton("确定",null).show()
                    }
                    4 -> runCatching {
                        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE,app.pkg))
                    }.onFailure { Toast.makeText(this,"无法打开应用通知设置",Toast.LENGTH_SHORT).show() }
                }
            }.setNegativeButton("关闭",null).show()
    }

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
            if (it == 0) "跟随原通知" else "显示 $it 秒"
        }.toTypedArray()
        val selected = MessageTiming.seconds.indexOf(MessageTiming.read(prefs, app.pkg))
        val note = text("保留原通知，可能出现第二张卡片。混合 2 会申请首次展开，可能显示正文。小窗手势由系统控制。", 14f, muted).apply {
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
            val privacyMark = if (prefs.getBoolean("privacy:${app.pkg}",false)) " · 隐藏内容" else ""
            col.addView(text(description + privacyMark + "  ›", 13f, accent))
            row.addView(col, LinearLayout.LayoutParams(0,-2,1f))
            col.setOnClickListener { appSettings(app) }
            icon.setOnClickListener { appSettings(app) }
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
            .setItems(arrayOf("① Android 实况 · 对照", "② 混合 1 · 基础",
                "③ 混合 2 · 首展与操作", "查看三组结果与时钟对照", "清除自测通知")) { _, option ->
                when (option) {
                    0, 1, 2 -> sendProbe(IslandLab.routes[option])
                    3 -> {
                        val result = getSharedPreferences("probe", MODE_PRIVATE).getString("last","暂无记录")
                        val report = "各组最近一次提交后约 1.5 秒\n" + IslandLab.summary(this) +
                            "\n\n最近自测页面\n$result\n\n当前通知结构\n" + IslandLab.snapshot() +
                            "\n\n小米字段、实况提升都无法证明手势生效。请目视确认下拉和回岛。"
                        AlertDialog.Builder(this).setTitle("混合协议对照")
                            .setMessage(report).setPositiveButton("确定",null).show()
                    }
                    4 -> nm.cancel(IslandLab.TEST)
                }
            }.setNegativeButton("关闭",null).show()
    }

    private fun sendProbe(route: String) {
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
            val runLabel = IslandLab.label(route)
            val token = android.os.SystemClock.elapsedRealtimeNanos()
            val intent = Intent(this, IslandProbeActivity::class.java)
                .putExtra("testName",runLabel).putExtra("token", token)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            val action = android.app.PendingIntent.getActivity(this, 602, intent,
                android.app.PendingIntent.FLAG_CANCEL_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
            val title = "Fusion · 原生岛测试"
            val body = "展开后下拉，观察测试页是否进入小窗"
            val builder = Notification.Builder(this,channel.id)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title).setContentText(body).setContentIntent(action)
                .setOngoing(true).setOnlyAlertOnce(true).setTimeoutAfter(120000L)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
            val notification = IslandLab.buildNative(this,builder,route,title,body,"测试",120,null,action)
            nm.notify(IslandLab.TEST,notification)
            getSharedPreferences("probe",MODE_PRIVATE).edit().putLong("token",token)
                .putString("sample:$route","等待读取，请留出 2 秒")
                .putString("last","$runLabel · 尚未进入测试页").apply()
            val app = applicationContext
            Handler(Looper.getMainLooper()).postDelayed({ IslandLab.sample(app,token,route) },1500L)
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
                    .setNegativeButton("复制诊断") { _,_ ->
                        val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Fusion 诊断",
                            "$health\nAndroid ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}\n" +
                            "Protocol: $protocol\ncanShowFocus: $focus\nAllowed: $ready\n测试通知 Promoted: $promoted\n" +
                            "原生鉴权与双向小窗：未验证"))
                        Toast.makeText(this,"已复制不含消息正文的诊断",Toast.LENGTH_SHORT).show()
                    }
                    .setPositiveButton("确定",null).show()
            }
        }.start()
    }

    override fun onResume() {
        super.onResume(); ListenerHealth.sync(this); loadApps(); main.removeCallbacks(tick); main.post(tick)
    }
    override fun onPause() { main.removeCallbacks(tick); super.onPause() }
    override fun onDestroy() { if (::windowCheck.isInitialized) windowCheck.close(); refreshGeneration++; main.removeCallbacksAndMessages(null); super.onDestroy() }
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
