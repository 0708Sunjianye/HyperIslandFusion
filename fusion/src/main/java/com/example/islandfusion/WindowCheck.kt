package com.example.islandfusion

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import rikka.shizuku.Shizuku

internal class WindowCheck(private val host: Activity) {
    private val main = Handler(Looper.getMainLooper())
    private val args = Shizuku.UserServiceArgs(ComponentName(host, WechatWindowService::class.java))
        .daemon(false).processNameSuffix("window_check").version(1)
    private var link: ServiceConnection? = null
    private var closed = false
    private val request = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == 708) main.post {
            if (!closed) {
                if (result == PackageManager.PERMISSION_GRANTED) show()
                else toast("未授权，未启动微信")
            }
        }
    }
    init { Shizuku.addRequestPermissionResultListener(request) }
    private fun toast(s: String) = Toast.makeText(host,s,Toast.LENGTH_LONG).show()
    fun close() {
        closed=true
        Shizuku.removeRequestPermissionResultListener(request)
        main.removeCallbacksAndMessages(null)
        release()
    }
    private fun release() {
        val active=link ?: return
        link=null
        runCatching { Shizuku.unbindUserService(args,active,true) }
    }
    private fun allowed() = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED &&
            Shizuku.getUid()==2000
    }.getOrDefault(false)
    fun show() {
        if (closed || host.isFinishing) return
        val status=runCatching {
            when {
                !Shizuku.pingBinder() -> "未连接，请启动 Shizuku 后重新进入"
                Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED -> "已连接，等待授权"
                Shizuku.getUid()!=2000 -> "仅支持 ADB 模式"
                else -> "已连接 · ADB 模式"
            }
        }.getOrDefault("尚未连接")
        val last=host.getSharedPreferences("window_check",0).getString("last","尚未测试")
        val d=AlertDialog.Builder(host).setTitle("微信系统小窗")
            .setMessage("Shizuku $status\n\n$last\n\n仅测试主微信入口。读取系统任务列表，在设备上只保留微信窗口模式与边界结果。小窗启动成功不代表已上岛。")
            .setNegativeButton("关闭",null)
        if(allowed()) {
            d.setPositiveButton("打开微信小窗"){_,_->start(true)}
            d.setNeutralButton("只检查窗口"){_,_->start(false)}
        } else d.setPositiveButton("申请授权"){_,_->
            runCatching {
                if (!Shizuku.pingBinder()) toast("请先启动 Shizuku")
                else if (Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED) toast("请确认使用 ADB 模式")
                else if (Shizuku.shouldShowRequestPermissionRationale()) toast("请在 Shizuku 的授权管理中允许 Fusion 测试版")
                else Shizuku.requestPermission(708)
            }.onFailure { toast("服务未连接，请重新打开测试页") }
        }
        d.show()
    }
    private fun finishCheck(conn: ServiceConnection, result: String) {
        if (closed || link !== conn) return
        release()
        val stamp=java.text.SimpleDateFormat("HH:mm:ss",java.util.Locale.ROOT).format(java.util.Date())
        host.getSharedPreferences("window_check",0).edit().putString("last","$stamp  $result").apply()
        toast(result)
    }
    private fun start(launch: Boolean) {
        if(link!=null){toast("检测中，请稍候");return}
        if(!allowed()){toast("Shizuku 已断开");return}
        val conn=object: ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                val current=this
                main.post {
                    if(closed || link !== current) return@post
                    Thread {
                        val s=runCatching { IWindowCheck.Stub.asInterface(binder).checkWechat(launch) }
                            .getOrNull() ?: "服务调用失败"
                        main.post { finishCheck(current,s) }
                    }.start()
                }
            }
            override fun onServiceDisconnected(name: ComponentName) {
                val current=this
                main.post { finishCheck(current,"服务已断开") }
            }
        }
        link=conn
        main.postDelayed({finishCheck(conn,"连接或检查超时")},26000L)
        runCatching { Shizuku.bindUserService(args,conn) }
            .onFailure { finishCheck(conn,"绑定失败 · "+it.javaClass.simpleName) }
    }
}
