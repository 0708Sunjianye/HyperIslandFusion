package com.example.islandfusion

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowInsets
import android.widget.*

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private lateinit var choices: Spinner
    private lateinit var entry: EditText

    private val handler = Handler(Looper.getMainLooper())

    private val poll = object : Runnable {
        override fun run() {
            refreshStatus()
            handler.postDelayed(this, 600)
        }
    }

    private fun dp(n: Int) =
        (n * resources.displayMetrics.density).toInt()

    private fun text(s: String, size: Float = 15f) =
        TextView(this).apply {
            text = s
            textSize = size
            setPadding(0, dp(8), 0, dp(8))
        }

    private fun button(s: String, action: () -> Unit) =
        Button(this).apply {
            text = s
            isAllCaps = false
            setOnClickListener { action() }
        }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)

        val prefs = FusionState.prefs(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }

        if (Build.VERSION.SDK_INT >= 35) {
            scroll.setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars()
                )
                v.setPadding(
                    bars.left,
                    bars.top,
                    bars.right,
                    bars.bottom
                )
                insets
            }
        }

        setContentView(scroll)

        root.addView(text("超级岛 Fusion", 28f))

        root.addView(
            text(
                "0.1.3 Debug · 小米 14 Pro / OS 4\n" +
                "免 Root · 无 Shizuku 依赖\n" +
                "SDK + 官方接口 + Live Updates"
            )
        )

        status = text("")
        root.addView(status)

        // 权限检测

        root.addView(
            button("检测超级岛权限") {
                checkIslandPermission()
            }
        )

        // Android Live Updates 测试

        root.addView(
            button("Android Live Updates 测试") {
                testLiveUpdates()
            }
        )

        root.addView(
            button("检查 Live Updates 状态") {
                checkLiveUpdates()
            }
        )

        root.addView(
            button("清除 Live Updates 测试通知") {
                getSystemService(
                    NotificationManager::class.java
                ).cancel(9002)
            }
        )

        // 小米官方接口测试

        root.addView(
            button("官方接口超级岛测试") {
                testOfficialIsland()
            }
        )

        root.addView(
            button("清除官方测试通知") {
                getSystemService(
                    NotificationManager::class.java
                ).cancel(9001)
            }
        )

        // 普通通知发送权限

        root.addView(
            button("1. 授予通知发送权限") {
                if (Build.VERSION.SDK_INT >= 33) {
                    requestPermissions(
                        arrayOf(
                            Manifest.permission.POST_NOTIFICATIONS
                        ),
                        10
                    )
                } else {
                    Toast.makeText(
                        this,
                        "当前系统无需此运行时授权",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )

        // 原版 SDK 测试

        root.addView(
            button("2. 发送原生超级岛测试（65%）") {
                if (!getSystemService(
                        NotificationManager::class.java
                    ).areNotificationsEnabled()
                ) {
                    Toast.makeText(
                        this,
                        "请先开启通知权限",
                        Toast.LENGTH_SHORT
                    ).show()
                } else if (FusionState.busy) {
                    Toast.makeText(
                        this,
                        "SDK 正忙或未返回",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    FusionState.submit(
                        this,
                        "Fusion 测试",
                        "实验进度 65%",
                        "Fusion",
                        65,
                        true
                    )
                }
            }
        )

        root.addView(
            text(
                "请观察摄像头旁是否出现系统原生岛。" +
                "仅显示普通通知不算测试成功。"
            )
        )

        // 通知监听权限

        root.addView(
            button("3. 打开通知使用权设置") {
                startActivity(
                    Intent(
                        Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
                    )
                )
            }
        )

        root.addView(
            text(
                "只有上岛测试成功后再启用自动转换。" +
                "通知使用权允许读取其他应用通知，请谨慎授权。"
            )
        )

        root.addView(
            Switch(this).apply {
                text = "启用白名单通知自动转换（默认关闭）"
                isChecked = prefs.getBoolean("enabled", false)

                setOnCheckedChangeListener { _, checked ->
                    prefs.edit()
                        .putBoolean("enabled", checked)
                        .apply()
                }
            }
        )

        root.addView(
            Switch(this).apply {
                text = "显示通知标题或摘要（默认关闭）"
                isChecked = prefs.getBoolean("details", false)

                setOnCheckedChangeListener { _, checked ->
                    prefs.edit()
                        .putBoolean("details", checked)
                        .apply()
                }
            }
        )

        // 应用白名单

        root.addView(text("应用白名单", 21f))

        choices = Spinner(this)
        root.addView(choices)

        root.addView(
            button("刷新最近发过通知的应用") {
                refreshChoices()
            }
        )

        root.addView(
            button("添加所选应用") {
                (choices.selectedItem as? String)?.let {
                    if (it != EMPTY) {
                        FusionState.add(this, it)
                    }
                }

                refreshList()
            }
        )

        entry = EditText(this).apply {
            hint = "也可输入包名，例如 com.whatsapp"
            isSingleLine = true
        }

        root.addView(entry)

        root.addView(
            button("添加包名") {
                val p = entry.text.toString().trim()

                if (RelayPolicy.validPackage(p, packageName)) {
                    FusionState.add(this, p)
                    entry.text.clear()
                    refreshList()
                } else {
                    Toast.makeText(
                        this,
                        "包名无效或为受保护的系统应用",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )

        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        root.addView(list)

        root.addView(
            text(
                "实验限制：15 秒全局限流；" +
                "只尝试新建通知，不保证原生更新、" +
                "自动下岛或操作按钮。" +
                "原始通知保持不变。"
            )
        )

        refreshChoices()
        refreshList()
    }

    // 小米超级岛权限诊断

    private fun checkIslandPermission() {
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
                    Uri.parse(
                        "content://miui.statusbar.notification.public"
                    ),
                    "canShowFocus",
                    null,
                    args
                )

                result?.get("canShowFocus")
                    ?.toString() ?: "未知"

            } catch (e: Exception) {
                "查询失败: ${e.javaClass.simpleName}"
            }

            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    AlertDialog.Builder(this)
                        .setTitle("超级岛权限诊断")
                        .setMessage(
                            "设备: ${Build.MODEL}\n" +
                            "Android: ${Build.VERSION.RELEASE}\n" +
                            "API: ${Build.VERSION.SDK_INT}\n\n" +
                            "Protocol: $protocol\n" +
                            "canShowFocus: $focus"
                        )
                        .setPositiveButton("确定", null)
                        .show()
                }
            }

        }.start()
    }

    // Android 原生 Live Updates 测试

    private fun testLiveUpdates() {

        if (Build.VERSION.SDK_INT < 37) {
            Toast.makeText(
                this,
                "当前测试版本面向 Android 17",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        try {

            val nm = getSystemService(
                NotificationManager::class.java
            )

            if (!nm.areNotificationsEnabled()) {
                Toast.makeText(
                    this,
                    "请先授予通知发送权限",
                    Toast.LENGTH_SHORT
                ).show()
                return
            }

            val channelId = "fusion_live_updates"

            val channel = NotificationChannel(
                channelId,
                "Android 实况通知",
                NotificationManager.IMPORTANCE_HIGH
            )

            nm.createNotificationChannel(channel)

            val notification = Notification.Builder(
                this,
                channelId
            )
                .setSmallIcon(
                    android.R.drawable.ic_popup_sync
                )
                .setContentTitle("Fusion Live Updates")
                .setContentText("实验进度 65%")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setRequestPromotedOngoing(true)
                .setShortCriticalText("65%")
                .setProgress(100, 65, false)
                .setTimeoutAfter(120000L)
                .build()

            nm.cancel(9002)
            nm.notify(9002, notification)

            Toast.makeText(
                this,
                "Live Updates 实况通知请求已发送",
                Toast.LENGTH_SHORT
            ).show()

        } catch (e: Exception) {

            AlertDialog.Builder(this)
                .setTitle("Live Updates 测试失败")
                .setMessage(
                    "${e.javaClass.simpleName}\n${e.message}"
                )
                .setPositiveButton("确定", null)
                .show()
        }
    }

    // 查询 Live Updates 实际状态

    private fun checkLiveUpdates() {

        if (Build.VERSION.SDK_INT < 37) {
            Toast.makeText(
                this,
                "当前测试版本面向 Android 17",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        try {

            val nm = getSystemService(
                NotificationManager::class.java
            )

            val active = nm.activeNotifications
                .firstOrNull { it.id == 9002 }
                ?.notification

            val allowed =
                nm.canPostPromotedNotifications()

            val eligible =
                active?.hasPromotableCharacteristics()

            val promoted = active?.let {
                (
                    it.flags and
                    Notification.FLAG_PROMOTED_ONGOING
                ) != 0
            }

            AlertDialog.Builder(this)
                .setTitle("Live Updates 诊断")
                .setMessage(
                    "Android: ${Build.VERSION.RELEASE}\n" +
                    "API: ${Build.VERSION.SDK_INT}\n\n" +
                    "Allowed: $allowed\n" +
                    "Eligible: $eligible\n" +
                    "Promoted: $promoted\n\n" +
                    "Allowed：系统是否允许实况通知\n" +
                    "Eligible：通知是否符合实况要求\n" +
                    "Promoted：系统是否已提升通知"
                )
                .setPositiveButton("确定", null)
                .show()

        } catch (e: Exception) {

            AlertDialog.Builder(this)
                .setTitle("Live Updates 诊断失败")
                .setMessage(
                    "${e.javaClass.simpleName}\n${e.message}"
                )
                .setPositiveButton("确定", null)
                .show()
        }
    }

    // 小米官方通知格式对照测试

    private fun testOfficialIsland() {

        try {

            val nm = getSystemService(
                NotificationManager::class.java
            )

            if (!nm.areNotificationsEnabled()) {
                Toast.makeText(
                    this,
                    "请先授予通知发送权限",
                    Toast.LENGTH_SHORT
                ).show()
                return
            }

            val channelId = "fusion_native_test"

            val channel = NotificationChannel(
                channelId,
                "原生超级岛测试",
                NotificationManager.IMPORTANCE_HIGH
            )

            nm.createNotificationChannel(channel)

            val params = """
                {
                  "param_v2": {
                    "protocol": 1,
                    "business": "fusion_diagnostic",
                    "islandFirstFloat": true,
                    "enableFloat": true,
                    "updatable": true,
                    "ticker": "Fusion测试",
                    "baseInfo": {
                      "type": 2,
                      "title": "原生超级岛测试",
                      "content": "实验进度 65%"
                    },
                    "param_island": {
                      "islandProperty": 1,
                      "islandTimeout": 120,
                      "dismissIsland": false,
                      "bigIslandArea": {
                        "imageTextInfoLeft": {
                          "type": 1,
                          "picInfo": {
                            "type": 1,
                            "pic": "miui.focus.pic_test"
                          },
                          "textInfo": {
                            "frontTitle": "Fusion",
                            "title": "65%",
                            "content": "运行中",
                            "useHighLight": false
                          }
                        },
                        "picInfo": {
                          "type": 1,
                          "pic": "miui.focus.pic_test"
                        }
                      },
                      "smallIslandArea": {
                        "picInfo": {
                          "type": 1,
                          "pic": "miui.focus.pic_test"
                        }
                      }
                    }
                  }
                }
            """.trimIndent()

            val pics = Bundle()

            pics.putParcelable(
                "miui.focus.pic_test",
                Icon.createWithResource(
                    this,
                    android.R.drawable.ic_popup_sync
                )
            )

            val extras = Bundle()

            extras.putBundle(
                "miui.focus.pics",
                pics
            )

            extras.putString(
                "miui.focus.param",
                params
            )

            val notification = Notification.Builder(
                this,
                channelId
            )
                .setSmallIcon(
                    android.R.drawable.ic_popup_sync
                )
                .setContentTitle("Fusion 原生测试")
                .setContentText("实验进度 65%")
                .setProgress(100, 65, false)
                .setTimeoutAfter(120000L)
                .addExtras(extras)
                .build()

            nm.cancel(9001)
            nm.notify(9001, notification)

            Toast.makeText(
                this,
                "官方格式通知已发送",
                Toast.LENGTH_SHORT
            ).show()

        } catch (e: Exception) {

            AlertDialog.Builder(this)
                .setTitle("官方接口测试异常")
                .setMessage(
                    "${e.javaClass.simpleName}\n${e.message}"
                )
                .setPositiveButton("确定", null)
                .show()
        }
    }

    // 刷新最近发送过通知的应用

    private fun refreshChoices() {

        val values = FusionState.observed()
            .ifEmpty { listOf(EMPTY) }

        choices.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            values
        )
    }

    // 刷新应用白名单

    private fun refreshList() {

        list.removeAllViews()

        val values = FusionState.allowed(this).sorted()

        if (values.isEmpty()) {
            list.addView(text("未选择任何应用"))
        }

        values.forEach { p ->

            list.addView(
                button("移除 $p") {
                    FusionState.remove(this, p)
                    refreshList()
                }
            )
        }
    }

    // 刷新主界面运行状态

    private fun refreshStatus() {

        status.text =
            "设备：${Build.MODEL} · " +
            "Android ${Build.VERSION.RELEASE} " +
            "(API ${Build.VERSION.SDK_INT})\n" +

            "通知监听：" +
            "${if (FusionState.connected) "已连接" else "未连接"}\n" +

            "SDK：${FusionState.status}"
    }

    override fun onResume() {
        super.onResume()

        refreshChoices()

        handler.removeCallbacks(poll)
        handler.post(poll)
    }

    override fun onPause() {
        handler.removeCallbacks(poll)
        super.onPause()
    }

    companion object {
        private const val EMPTY =
            "暂无，请先让目标应用发送通知"
    }
}
