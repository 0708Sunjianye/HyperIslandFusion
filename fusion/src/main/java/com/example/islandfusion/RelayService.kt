package com.example.islandfusion

import android.app.Notification
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.content.IntentFilter
import android.graphics.Rect
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.Toast
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.app.job.JobService
import android.app.job.JobParameters
import android.content.ComponentName
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.LruCache

internal object MessageTiming {
    val seconds = listOf(3, 5, 10, 30, 60, 0)
    fun read(prefs: SharedPreferences, pkg: String): Int =
        prefs.getInt("duration:$pkg", 5).takeIf { it in seconds } ?: 5
}

class RelayService : NotificationListenerService() {

    private data class Candidate(
        val key: String, val sourceKey: String, val pkg: String, val label: String,
        val text: String, val mode: String, val progress: Int?, val signature: Int,
        val click: PendingIntent?, val chip: String, val cardTitle: String,
        val originalIcon: Icon?, val duration: Int, val bar: Boolean
    )
    private data class Record(
        val id: Int, val candidate: Candidate, val sentAt: Long, val ttl: Long,
        val expiry: Runnable
    )
    private val main = Handler(Looper.getMainLooper())
    private val records = linkedMapOf<String, Record>()
    private val pending = mutableMapOf<String, Candidate>()
    private val scheduled = mutableMapOf<String, Runnable>()
    private val lastMessage = linkedMapOf<String, Int>()
    private val icons = LruCache<String, Bitmap>(32)
    private var nextId = 10000
    private val tagName = "fusion_auto_island"
    private val interval = 700L
    private val prefs get() = FusionState.prefs(this)
    private val nm get() = getSystemService(NotificationManager::class.java)
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == "enabled" || key == "allowed" || key == "details" ||
            key.startsWith("bar:") || key.startsWith("mode:") || key.startsWith("duration:")) {
            main.post {
                if (!FusionState.connected) return@post
                if (key == null || !prefs.getBoolean("enabled", false) || key == "details") {
                    clearAll()
                } else {
                    for (k in records.keys + pending.keys) {
                        val c = pending[k] ?: records[k]?.candidate ?: continue
                        if (!allowed(c)) remove(k)
                    }
                }
                lastMessage.clear()
                restoreLinked()
            }
        }
    }

    private fun linked(pkg: String) = prefs.getBoolean("enabled", false) &&
        pkg in FusionState.allowed(this) && mode(pkg) == "message" && MessageTiming.read(prefs,pkg) == 0

    // Replay only linked notifications. Timed alerts never replay on reconnect.
    private fun restoreLinked() {
        if (!prefs.getBoolean("enabled", false) || !FusionState.connected) return
        val targets = FusionState.allowed(this).filter { linked(it) }.toSet()
        if (targets.isEmpty()) return
        val snapshot = runCatching { activeNotifications }.getOrNull() ?: return
        for (item in snapshot.sortedByDescending { it.postTime }) {
            if (item.packageName !in targets) continue
            val k = "message:${item.packageName}"
            if (k !in records && k !in pending) onNotificationPosted(item)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_USER_PRESENT) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screen, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(screen, filter)
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }
    override fun onListenerConnected() {
        super.onListenerConnected()
        FusionState.connected = true
        ListenerHealth.mark(this, "连接")
        ListenerHealth.sync(this)
        nm.activeNotifications.filter { it.tag == tagName }.forEach { nm.cancel(tagName,it.id) }
        FusionState.status = "自动上岛已就绪"
        runCatching { activeNotifications?.forEach {
            if (RelayPolicy.validPackage(it.packageName,packageName)) FusionState.observe(it.packageName)
        } }
        restoreLinked()
    }
    override fun onListenerDisconnected() {
        FusionState.connected = false
        clearAll()
        super.onListenerDisconnected()
        ListenerHealth.mark(this, "断开")
        ListenerHealth.recover(this)
    }
    override fun onDestroy() {
        unregisterReceiver(screen)
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        FusionState.connected = false; clearAll(); main.removeCallbacksAndMessages(null)
        super.onDestroy()
        ListenerHealth.recover(applicationContext)
    }

    private fun mode(pkg: String) = prefs.getString("mode:$pkg", "progress") ?: "progress"
    private fun allowed(c: Candidate) =
        prefs.getBoolean("enabled",false) && c.pkg in FusionState.allowed(this) && mode(c.pkg) == c.mode &&
        (c.mode != "message" || (c.duration == MessageTiming.read(prefs,c.pkg) &&
            c.bar == prefs.getBoolean("bar:${c.pkg}", false)))


    private data class MessageFields(
        val sender: String, val body: String, val searchable: String,
        val signature: Int
    )

    @Suppress("DEPRECATION")
    private fun messageFields(n: Notification): MessageFields {
        val e = n.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = e.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val big = e.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val lines = e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.map { it.toString() }.orEmpty()
        val messages: List<Notification.MessagingStyle.Message> = runCatching {
            val bundles = e.getParcelableArray(Notification.EXTRA_MESSAGES)
            if (bundles.isNullOrEmpty()) emptyList<Notification.MessagingStyle.Message>()
            else Notification.MessagingStyle.Message.getMessagesFromBundleArray(bundles).toList()
        }.getOrElse { emptyList() }
        val latest = messages.lastOrNull()
        val sender = latest?.senderPerson?.name?.toString()
            .orEmpty().ifBlank { title }
        val actual = latest?.text?.toString().orEmpty()
            .ifBlank { big }
            .ifBlank { body }
            .ifBlank { lines.lastOrNull().orEmpty() }
        val messageTexts = messages.joinToString(" ") {
            "${it.senderPerson?.name?.toString().orEmpty()} ${it.text?.toString().orEmpty()}"
        }
        val searchable = "$title $body $big ${lines.joinToString(" ")} $sender $actual $messageTexts"
        val signature = listOf(title,body,big,lines,sender,actual,latest?.timestamp).hashCode()
        return MessageFields(sender,actual,searchable,signature)
    }

    private fun compact(value: String, max: Int): String {
        val clean = RelayPolicy.clean(value, 120)
        if (clean.codePointCount(0, clean.length) <= max) return clean
        return clean.substring(0, clean.offsetByCodePoints(0,max - 1)) + "…"
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (Build.VERSION.SDK_INT < 37 || !RelayPolicy.validPackage(sbn.packageName,packageName)) return
        val pkg = sbn.packageName
        FusionState.observe(pkg)
        if(!prefs.getBoolean("enabled",false) || pkg !in FusionState.allowed(this)) {
            removeSource(sbn.key); return
        }
        val n = sbn.notification
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0 ||
            (n.flags and Notification.FLAG_PROMOTED_ONGOING) != 0 ||
            n.visibility == Notification.VISIBILITY_SECRET) {
            removeSource(sbn.key); return
        }
        val e = n.extras
        val fields = messageFields(n)
        if (RelayPolicy.sensitiveText(fields.searchable)) {
            removeSource(sbn.key); return
        }
        val progress = RelayPolicy.progress(e.getInt(Notification.EXTRA_PROGRESS_MAX),
            e.getInt(Notification.EXTRA_PROGRESS),e.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        val isOngoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val selectedMode = mode(pkg)
        // Do not promote ads, alerts or arbitrary persistent background services by default.
        if (progress != null && progress >= 100) { removeSource(sbn.key); return }
        when(selectedMode) {
            "progress" -> if(progress == null) { removeSource(sbn.key); return }
            "ongoing" -> if(!isOngoing && progress == null) { removeSource(sbn.key); return }
            "message" -> if(isOngoing || progress != null || !sbn.isClearable ||
                (fields.sender.isBlank() && fields.body.isBlank())) { removeSource(sbn.key); return }
            else -> return
        }
        val label = RelayPolicy.clean(runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg,0)).toString()
        }.getOrElse {
            if(pkg == "com.android.providers.downloads") "系统下载管理器" else pkg.substringAfterLast('.')
        },40)
        val generic = when { progress != null -> "任务进行中"; selectedMode == "message" -> "新消息"; else -> "服务进行中" }
        val showDetails = prefs.getBoolean("details",false)
        val detail = if(showDetails) {
            RelayPolicy.clean(fields.body.ifBlank { fields.sender },90).ifBlank { generic }
        } else generic
        val cardTitle = if (showDetails && selectedMode == "message" && fields.sender.isNotBlank()) {
            "$label · ${RelayPolicy.clean(fields.sender,32)}"
        } else label
        val chip = when {
            progress != null -> "$progress%"
            selectedMode == "message" && showDetails -> {
                val sender = RelayPolicy.clean(fields.sender,32)
                val body = RelayPolicy.clean(fields.body,90)
                val joined = if (sender.isNotBlank() && body.isNotBlank()) "$sender:$body" else detail
                // Short sender + short body when they fit; otherwise prioritize message text.
                compact(if (joined.codePointCount(0,joined.length)<=7) joined else body.ifBlank { sender }.ifBlank { generic },7)
            }
            selectedMode == "message" -> "新消息"
            else -> "进行中"
        }
        val signature = listOf(fields.signature,progress,detail,chip,cardTitle).hashCode()
        if(selectedMode == "message") {
            if(lastMessage[sbn.key] == signature && !linked(pkg)) return
            lastMessage[sbn.key] = signature
            if(lastMessage.size > 256) lastMessage.remove(lastMessage.keys.first())
        }
        val key = if(selectedMode == "message") "message:$pkg" else sbn.key
        queue(Candidate(key,sbn.key,pkg,label,detail,selectedMode,progress,signature,n.contentIntent,
            chip,cardTitle,n.smallIcon,if (selectedMode == "message") MessageTiming.read(prefs,pkg) else 300,
            selectedMode == "message" && prefs.getBoolean("bar:$pkg",false)))
    }

    private fun queue(c: Candidate) {
        if(!allowed(c)) return
        val old = records[c.key]
        if(c.key !in pending && old != null && old.candidate.signature == c.signature &&
            old.candidate.sourceKey == c.sourceKey) return
        if(old == null && c.key !in pending && (records.keys + pending.keys).toSet().size >= 4) return
        pending[c.key] = c
        val delay = (interval - (SystemClock.elapsedRealtime() - (old?.sentAt ?: -interval))).coerceAtLeast(0)
        if(delay == 0L) {
            scheduled.remove(c.key)?.let { main.removeCallbacks(it) }
            flush(c.key)
        } else if(c.key !in scheduled) {
            val job = Runnable { scheduled.remove(c.key); flush(c.key) }
            scheduled[c.key] = job
            main.postDelayed(job,delay)
        }
    }

    private fun appBitmap(pkg: String): Bitmap? {
        icons.get(pkg)?.let { return it }
        return runCatching {
            val d = packageManager.getApplicationIcon(pkg)
            val size = (resources.displayMetrics.density * 48).toInt().coerceIn(48,144)
            Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888).also {
                d.setBounds(0,0,size,size); d.draw(Canvas(it)); icons.put(pkg,it)
            }
        }.getOrNull()
    }

    private fun flush(key: String) {
        val c = pending.remove(key) ?: return
        if(!allowed(c) || !FusionState.connected) { remove(key); return }
        if(Build.VERSION.SDK_INT < 37) return
        try {
            if (c.bar) {
                val old = records[key]
                old?.expiry?.let { main.removeCallbacks(it) }
                val ttl = c.duration * 1000L
                val expiry = Runnable { remove(key) }
                records[key] = Record(-1, c, SystemClock.elapsedRealtime(), ttl, expiry)
                if (ttl > 0L) main.postDelayed(expiry, ttl)
                showBar(c)
                return
            }
            if(!nm.areNotificationsEnabled() || !nm.canPostPromotedNotifications()) {
                remove(key); FusionState.status = "实况通知权限不可用"; return
            }
            val old = records[key]
            val id = old?.id ?: nextId++
            val ttl = c.duration * 1000L
            val channelId = if (c.mode == "message") "fusion_messages_v4" else "fusion_live_relay"
            val channel = if (c.mode == "message") {
                NotificationChannel(channelId, "消息岛（静音）", NotificationManager.IMPORTANCE_LOW).apply {
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
            } else NotificationChannel(channelId, "Fusion 自动超级岛", NotificationManager.IMPORTANCE_HIGH)
            nm.createNotificationChannel(channel)
            val builder = Notification.Builder(this,channelId)
                .setSmallIcon(android.R.drawable.ic_popup_sync)
                .setContentTitle(c.cardTitle)
                .setContentText(c.text)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setRequestPromotedOngoing(true)
                .setShortCriticalText(c.chip)
            if (ttl > 0L) builder.setTimeoutAfter(ttl)
            // Use source small icon when accessible. Some SystemUI versions still use Fusion's attribution.
            c.originalIcon?.let { icon ->
                if(runCatching { icon.loadDrawable(this) != null }.getOrDefault(false)) {
                    builder.setSmallIcon(icon)
                }
            }
            c.progress?.let { builder.setProgress(100,it,false) }
            appBitmap(c.pkg)?.let { builder.setLargeIcon(it) }
            c.click?.let { builder.setContentIntent(it) }
            nm.notify(tagName,id,builder.build())
            old?.expiry?.let { main.removeCallbacks(it) }
            val expiry = Runnable {
                if (key in pending) flush(key) else remove(key)
            }
            records[key] = Record(id,c,SystemClock.elapsedRealtime(),ttl,expiry)
            if (ttl > 0L) main.postDelayed(expiry,ttl)
            if (c.mode == "message") ListenerHealth.mark(this, "消息转发")
            FusionState.status = "已发送：${c.label}" + (c.progress?.let { " $it%" } ?: "")
        } catch(e: Exception) {
            FusionState.status = "自动上岛异常：${e.javaClass.simpleName}"
        }
    }

    override fun onNotificationRemoved(
        sbn: StatusBarNotification,
        rankingMap: NotificationListenerService.RankingMap,
        reason: Int
    ) {
        if (sbn.packageName == packageName) {
            if (sbn.tag == tagName) {
                val k = records.entries.firstOrNull { it.value.id == sbn.id }?.key ?: return
                val old = records.remove(k) ?: return
                main.removeCallbacks(old.expiry)
                // A user dismissal must not cancel the source or immediately repost the card.
            }
            return
        }
        lastMessage.remove(sbn.key)
        removeSource(sbn.key)
    }
    private fun removeSource(sourceKey: String) {
        val keys = (records.keys + pending.keys).toSet()
        for(k in keys) {
            // New message may have superseded an older one from the same app.
            val next = pending[k]
            if(next != null && next.sourceKey != sourceKey) continue
            if(next?.sourceKey == sourceKey || records[k]?.candidate?.sourceKey == sourceKey) {
                val old = next ?: records[k]?.candidate
                remove(k)
                if (old != null && old.duration == 0) {
                    main.post { restoreLinked() }
                }
            }
        }
    }
    private fun remove(key: String) {
        scheduled.remove(key)?.let { main.removeCallbacks(it) }
        pending.remove(key)
        records.remove(key)?.let {
            main.removeCallbacks(it.expiry)
            if (it.candidate.bar) {
                if (visibleKey == key) {
                    hideBar()
                    main.post { if (visibleKey == null) showLatest() }
                }
            } else runCatching { nm.cancel(tagName,it.id) }
            Unit
        }
    }
    private var barView: LinearLayout? = null
    private var visibleKey: String? = null
    private val wm by lazy { getSystemService(Context.WINDOW_SERVICE) as WindowManager }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) hideBar()
            if (intent.action == Intent.ACTION_USER_PRESENT) showLatest()
        }
    }

    private fun unlocked(): Boolean =
        (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive &&
        !(getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked

    private fun hideBar() {
        barView?.let { view -> runCatching { wm.removeViewImmediate(view) } }
        barView = null
        visibleKey = null
    }

    private fun showLatest() {
        if (!FusionState.connected) return
        records.values.filter { it.candidate.bar && allowed(it.candidate) &&
            (it.ttl == 0L || SystemClock.elapsedRealtime() - it.sentAt < it.ttl) }
            .maxByOrNull { it.sentAt }?.let { showBar(it.candidate) }
    }

    private fun px(dp: Int) = (resources.displayMetrics.density * dp + 0.5f).toInt()

    private fun showBar(c: Candidate) {
        hideBar()
        if (!unlocked()) return
        if (!Settings.canDrawOverlays(this)) {
            FusionState.status = "请允许 Fusion 显示悬浮窗"
            return
        }
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), 0, px(16), 0)
            background = GradientDrawable().apply {
                setColor(0xFA15171D.toInt())
                cornerRadius = px(24).toFloat()
            }
            elevation = px(5).toFloat()
            filterTouchesWhenObscured = true
        }
        appBitmap(c.pkg)?.let { bitmap ->
            row.addView(ImageView(this).apply { setImageBitmap(bitmap) },
                LinearLayout.LayoutParams(px(26), px(26)).apply { marginEnd = px(9) })
        }
        val title = TextView(this).apply {
            text = c.cardTitle + "  " + c.text
            setTextColor(android.graphics.Color.WHITE)
            textSize = 14f
            maxLines = 1
            maxWidth = minOf(px(270), (resources.displayMetrics.widthPixels - px(108)).coerceAtLeast(px(80)))
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        row.addView(title)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, px(46),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = px(6)
        }
        var startY = 0f
        var startX = 0f
        row.setOnClickListener { openMessage(c, false) }
        row.setOnTouchListener { view, event ->
            val dy = event.rawY - startY
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startY = event.rawY
                    startX = event.rawX
                }
                MotionEvent.ACTION_MOVE -> {
                    params.y = px(6) + dy.toInt().coerceIn(0, px(105))
                    runCatching { wm.updateViewLayout(view, params) }
                    title.text = if (dy >= px(48)) "松手尝试小窗打开 · " + c.label else c.cardTitle + "  " + c.text
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    params.y = px(6)
                    runCatching { wm.updateViewLayout(view, params) }
                    title.text = c.cardTitle + "  " + c.text
                    if (event.actionMasked == MotionEvent.ACTION_UP && barView === view) {
                        when {
                            dy >= px(48) -> openMessage(c, true)
                            dy < -px(16) || kotlin.math.abs(event.rawX - startX) > px(55) -> remove(c.key)
                            kotlin.math.abs(dy) < px(12) -> view.performClick()
                        }
                    }
                }
            }
            true
        }
        runCatching { wm.addView(row, params) }.onSuccess {
            barView = row
            visibleKey = c.key
            FusionState.status = "单卡悬浮条 · " + c.label
            ListenerHealth.mark(this, "消息转发")
        }.onFailure { FusionState.status = "悬浮条失败 · " + it.javaClass.simpleName }
    }

    private fun openMessage(c: Candidate, small: Boolean) {
        if (!unlocked() || !allowed(c) || records[c.key]?.candidate !== c || c.key in pending) return
        val action = c.click
        if (action == null || !action.isActivity || action.creatorPackage != c.pkg) {
            Toast.makeText(this,"请从原通知打开此消息",Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val options = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= 36) {
                options.setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE)
            }
            if (small) {
                val r = wm.currentWindowMetrics.bounds
                val x = r.width() / 8
                val y = r.height() / 6
                options.setLaunchBounds(Rect(r.left+x, r.top+y, r.right-x, r.bottom-y))
            }
            action.send(this, 0, null, null, null, null, options.toBundle())
        }.onFailure {
            Toast.makeText(this,"未能打开，请点微信原通知",Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearAll() {
        hideBar()
        (records.keys + pending.keys + scheduled.keys).toSet().forEach { remove(it) }
        lastMessage.clear()
    }
}

// Keep the UI, listener and scheduler in the same default application process.
internal object ListenerHealth {
    private const val JOB = 41027
    private var lastRequest = -60000L
    private fun log(ctx: Context) = ctx.getSharedPreferences("listener_health", Context.MODE_PRIVATE)
    fun mark(ctx: Context, event: String) {
        log(ctx).edit().putLong(event, System.currentTimeMillis()).apply()
    }
    fun granted(ctx: Context): Boolean = runCatching {
        val manager = ctx.getSystemService(NotificationManager::class.java) ?: return false
        manager.isNotificationListenerAccessGranted(ComponentName(ctx, RelayService::class.java))
    }.getOrDefault(false)

    private fun wanted(ctx: Context) = FusionState.prefs(ctx).getBoolean("enabled", false) && granted(ctx)

    fun recover(ctx: Context) {
        if (FusionState.connected || !wanted(ctx)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRequest < 30000L) return
        lastRequest = now
        runCatching {
            NotificationListenerService.requestRebind(ComponentName(ctx, RelayService::class.java))
            mark(ctx, "请求重连")
        }.onFailure { mark(ctx, "请求异常") }
    }

    fun sync(ctx: Context) {
        val jobs = ctx.getSystemService(JobScheduler::class.java) ?: return
        runCatching {
            if (!wanted(ctx)) {
                jobs.cancel(JOB)
            } else {
                if (jobs.getPendingJob(JOB) == null) {
                    val job = JobInfo.Builder(JOB, ComponentName(ctx, ListenerCheckJob::class.java))
                        .setPeriodic(15 * 60 * 1000L)
                        .build()
                    if (jobs.schedule(job) != JobScheduler.RESULT_SUCCESS) mark(ctx, "调度失败")
                }
            }
        }.onFailure { mark(ctx, "调度失败") }
        recover(ctx)
    }

    fun report(ctx: Context): String {
        val formatter = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.CHINA)
        val history = log(ctx)
        val lines = listOf("连接","断开","请求重连","请求异常","定期检查","调度失败","消息转发").map { label ->
            val time = history.getLong(label, 0L)
            label + "  " + if (time > 0L) formatter.format(java.util.Date(time)) else "暂无"
        }
        val scheduled = runCatching {
            ctx.getSystemService(JobScheduler::class.java)?.getPendingJob(JOB) != null
        }.getOrDefault(false)
        val exit = runCatching {
            val am = ctx.getSystemService(android.app.ActivityManager::class.java)
            am?.getHistoricalProcessExitReasons(ctx.packageName, 0, 1)?.firstOrNull()?.let {
                val cause = when (it.reason) {
                    android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "用户操作或任务清理"
                    android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "内存不足"
                    android.app.ApplicationExitInfo.REASON_CRASH -> "应用崩溃"
                    android.app.ApplicationExitInfo.REASON_ANR -> "应用无响应"
                    else -> "系统原因码 ${it.reason}"
                }
                formatter.format(java.util.Date(it.timestamp)) + " " + cause
            }
        }.getOrNull()
        return "监听授权  " + (if (granted(ctx)) "已开启" else "未开启") +
            "\n定期检查  " + (if (scheduled) "已安排" else "未安排") +
            "\n" + lines.joinToString("\n") + "\n上次退出  " + (exit ?: "暂无")
    }
}

class ListenerCheckJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        ListenerHealth.mark(this, "定期检查")
        ListenerHealth.sync(this)
        return false
    }
    override fun onStopJob(params: JobParameters): Boolean = false
}

class FusionStartup : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            ListenerHealth.sync(context)
        }
    }
}
