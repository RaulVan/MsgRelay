package cn.ppps.forwarder.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.IBinder
import android.text.TextUtils
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Observer
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import cn.ppps.forwarder.App
import cn.ppps.forwarder.R
import cn.ppps.forwarder.activity.MainActivity
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.entity.action.AlarmSetting
import cn.ppps.forwarder.utils.ACTION_START
import cn.ppps.forwarder.utils.ACTION_STOP
import cn.ppps.forwarder.utils.ACTION_STOP_ALARM
import cn.ppps.forwarder.utils.ACTION_UPDATE_NOTIFICATION
import cn.ppps.forwarder.utils.CommonUtils
import cn.ppps.forwarder.utils.EVENT_ALARM_ACTION
import cn.ppps.forwarder.utils.EVENT_FRPC_RUNNING_ERROR
import cn.ppps.forwarder.utils.EVENT_FRPC_RUNNING_SUCCESS
import cn.ppps.forwarder.utils.FRONT_CHANNEL_ID
import cn.ppps.forwarder.utils.FRONT_CHANNEL_NAME
import cn.ppps.forwarder.utils.FRONT_NOTIFY_ID
import cn.ppps.forwarder.utils.FlashUtils
import cn.ppps.forwarder.utils.INTENT_FRPC_APPLY_FILE
import cn.ppps.forwarder.utils.HttpServerUtils
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.TASK_CONDITION_CRON
import cn.ppps.forwarder.utils.VibrationUtils
import cn.ppps.forwarder.utils.task.CronJobScheduler
import cn.ppps.forwarder.workers.LoadAppListWorker
import com.jeremyliao.liveeventbus.LiveEventBus
import com.xuexiang.xutil.XUtil
import frpclib.Frpclib
import io.reactivex.Single
import io.reactivex.SingleObserver
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.CompositeDisposable
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

@SuppressLint("SimpleDateFormat")
@Suppress("PrivatePropertyName", "DeferredResultUnused", "OPT_IN_USAGE", "DEPRECATION")
class ForegroundService : Service() {

    private val TAG: String = ForegroundService::class.java.simpleName
    private var notificationManager: NotificationManager? = null
    private var defaultLargeIcon: Bitmap? = null
    private var alarmLargeIcon: Bitmap? = null

    private val compositeDisposable = CompositeDisposable()
    private val frpcObserver = Observer { uid: String ->
        if (!App.FrpclibInited || Frpclib.isRunning(uid)) return@Observer

        Core.frpc.get(uid).flatMap { (uid1, _, config) ->
            val error = Frpclib.runContent(uid1, config)
            Single.just(error)
        }.subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread()).subscribe(object : SingleObserver<String> {
            override fun onSubscribe(d: Disposable) {
                compositeDisposable.add(d)
            }

            override fun onError(e: Throwable) {
                e.printStackTrace()
                Log.e(TAG, "onError: ${e.message}")
                LiveEventBus.get(EVENT_FRPC_RUNNING_ERROR, String::class.java).post(uid)
            }

            override fun onSuccess(msg: String) {
                if (!TextUtils.isEmpty(msg)) {
                    Log.e(TAG, msg)
                    LiveEventBus.get(EVENT_FRPC_RUNNING_ERROR, String::class.java).post(uid)
                } else {
                    LiveEventBus.get(EVENT_FRPC_RUNNING_SUCCESS, String::class.java).post(uid)
                }
            }
        })
    }

    // 振动控制（懒加载：仅在实际触发警报动作时初始化，避免常驻持有硬件服务）
    private var vibrationUtils: VibrationUtils? = null
    private var isVibrating = false

    // 闪光灯控制（懒加载：消除启动即绑定 CameraManager 导致常驻后台衍生 CameraManagerGl 硬件 Binder 线程）
    private var flashUtils: FlashUtils? = null
    private var isFlash = false

    // 音乐播放器
    private var alarmPlayer: MediaPlayer? = null
    private var alarmPlayTimes = 0
    private val alarmObserver = Observer<AlarmSetting> { alarm ->
        Log.d(TAG, "Received alarm: $alarm")
        //停止振动
        vibrationUtils?.let {
            if (it.isVibrating) it.stopVibration()
        }
        //停止闪光灯
        flashUtils?.let {
            if (it.isFlashing) it.stopFlashing()
            if (alarm.action != "start") {
                it.release()
                flashUtils = null
            }
        }
        //停止播放音乐
        alarmPlayer?.release()
        alarmPlayer = null
        if (alarm.action == "start") {
            //播放音乐
            if (alarm.playTimes >= 0) {
                //获取音量
                val audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
                val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val currentVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                Log.d(TAG, "maxVolume=$maxVolume, currentVolume=$currentVolume")
                //设置音量
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, (maxVolume * alarm.volume / 100), 0)
                //播放音乐
                alarmPlayer = MediaPlayer().apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                        val audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
                        setAudioAttributes(audioAttributes)
                    } else {
                        // 对于 Android 5.0 之前的版本，使用 setAudioStreamType
                        val audioStreamType = AudioManager.STREAM_ALARM
                        setAudioStreamType(audioStreamType)
                    }

                    try {
                        if (alarm.music.isEmpty() || !File(alarm.music).exists()) {
                            val fd = resources.openRawResourceFd(R.raw.alarm)
                            setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
                        } else {
                            setDataSource(alarm.music)
                        }

                        setOnPreparedListener {
                            Log.d(TAG, "MediaPlayer prepared")
                            start()
                            alarmPlayTimes++
                            //更新通知栏
                            updateNotification(alarm.description, R.drawable.auto_task_icon_alarm, true)
                        }

                        setOnCompletionListener {
                            Log.d(TAG, "MediaPlayer completed")
                            if (alarm.playTimes == 0 || alarmPlayTimes < alarm.playTimes) {
                                start()
                                alarmPlayTimes++
                            } else {
                                stop()
                                reset()
                                release()
                                alarmPlayer = null
                                alarmPlayTimes = 0
                                //恢复音量
                                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, currentVolume, 0)
                                //恢复通知栏
                                updateNotification(SettingUtils.notifyContent)
                            }
                        }

                        setOnErrorListener { _, what, extra ->
                            Log.e(TAG, "MediaPlayer error: what=$what, extra=$extra")
                            release()
                            return@setOnErrorListener true
                        }

                        setVolume(alarm.volume / 100F, alarm.volume / 100F)
                        prepareAsync()
                    } catch (e: Exception) {
                        Log.e(TAG, "MediaPlayer Exception: ${e.message}")
                    }
                }
            }
            //振动提醒
            if (alarm.repeatTimes >= 0) {
                isVibrating = true
                val vib = vibrationUtils ?: VibrationUtils(this).also { vibrationUtils = it }
                vib.startVibration(alarm.vibrate, alarm.repeatTimes)
            }
            //闪光灯提醒
            if (alarm.flashTimes >= 0) {
                val flash = flashUtils ?: FlashUtils(this).also { flashUtils = it }
                if (flash.isFlashSupported) {
                    isFlash = true
                    flash.startFlashing(alarm.flash, alarm.flashTimes)
                }
            }
        }
    }

    companion object {
        @Volatile
        var isRunning = false
    }

    override fun onCreate() {
        super.onCreate()

        //纯客户端模式
        if (SettingUtils.enablePureClientMode) return

        //创建通知渠道（不在此处初始化 VibrationUtils / FlashUtils，杜绝无警报场景下常驻绑定 CameraService）
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {

        //纯客户端模式
        if (SettingUtils.enablePureClientMode) return START_NOT_STICKY

        if (intent != null) {
            when (intent.action) {
                ACTION_START -> {
                    startForegroundService()
                }

                ACTION_STOP -> {
                    stopForegroundService()
                }

                ACTION_UPDATE_NOTIFICATION -> {
                    updateNotification(foregroundNotificationContent())
                }

                ACTION_STOP_ALARM -> {
                    alarmPlayer?.release()
                    alarmPlayer = null
                    vibrationUtils?.let { if (it.isVibrating) it.stopVibration() }
                    flashUtils?.let {
                        if (it.isFlashing) it.stopFlashing()
                        it.release()
                    }
                    flashUtils = null
                    updateNotification(SettingUtils.notifyContent)
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        //非纯客户端模式
        if (!SettingUtils.enablePureClientMode) stopForegroundService()
        flashUtils?.release()
        flashUtils = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? {
        return null
    }

    private fun startForegroundService() {
        if (isRunning) return
        isRunning = true

        val notification = createNotification(foregroundNotificationContent())
        startForeground(FRONT_NOTIFY_ID, notification)

        try {
            // 仅当通知监听服务已授权但尚未建立连接时才触发组件重绑，避免已连接状态下反复 disable/enable 组件引发系统服务抖动
            if (SettingUtils.enableAppNotify && !NotificationService.isConnected && CommonUtils.isNotificationListenerServiceEnabled(this)) {
                CommonUtils.toggleNotificationListenerService(this)
            }

            //启动定时任务
            val appScope = (application as App).applicationScope
            appScope.launch(Dispatchers.IO) {
                val taskList = Core.task.getByType(TASK_CONDITION_CRON)
                taskList.forEach { task ->
                    Log.d(TAG, "task = $task")
                    CronJobScheduler.cancelTask(task.id)
                    CronJobScheduler.scheduleTask(task)
                }
            }

            //异步获取所有已安装 App 信息
            if (SettingUtils.enableLoadAppList) {
                val request = OneTimeWorkRequestBuilder<LoadAppListWorker>().build()
                WorkManager.getInstance(XUtil.getContext()).enqueue(request)
            }

            //启动 Frpc
            if (App.FrpclibInited) {
                //监听Frpc启动指令
                LiveEventBus.get(INTENT_FRPC_APPLY_FILE, String::class.java).observeForever(frpcObserver)
                //自启动的Frpc
                appScope.launch(Dispatchers.IO) {
                    val frpcList = Core.frpc.getAutorun()

                    if (frpcList.isEmpty()) {
                        Log.d(TAG, "没有自启动的Frpc")
                        return@launch
                    }

                    for (frpc in frpcList) {
                        Log.d(TAG, "自启动的Frpc: $frpc")
                        appScope.launch(Dispatchers.IO) {
                            val error = Frpclib.runContent(frpc.uid, frpc.config)
                            Log.d(TAG, "自启动的Frpc: uid=${frpc.uid}, error=$error")
                            if (!TextUtils.isEmpty(error)) {
                                Log.e(TAG, error)
                            }
                        }
                    }
                }
            }

            //播放警报
            LiveEventBus.get<AlarmSetting>(EVENT_ALARM_ACTION).observeForever(alarmObserver)

        } catch (e: Exception) {
            handleException(e, "startForegroundService")
        }

    }

    private fun stopForegroundService() {
        try {
            stopForeground(true)
            stopSelf()
            compositeDisposable.dispose()
            isRunning = false
            alarmPlayer?.release()
            alarmPlayer = null
            //停止振动
            vibrationUtils?.let {
                if (it.isVibrating) it.stopVibration()
            }
            //停止闪光灯并释放相机句柄
            flashUtils?.let {
                if (it.isFlashing) it.stopFlashing()
                it.release()
            }
            flashUtils = null
        } catch (e: Exception) {
            handleException(e, "stopForegroundService")
        }
    }

    private fun createNotificationChannel() {
        notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // 常驻后台服务通知采用静默低打扰级别，避免通知文本更新时触发震动、提示音或呼吸灯耗电
            val importance = NotificationManager.IMPORTANCE_LOW
            val notificationChannel = NotificationChannel(FRONT_CHANNEL_ID, FRONT_CHANNEL_NAME, importance).apply {
                description = getString(R.string.notification_content)
                enableLights(false)
                enableVibration(false)
                setSound(null, null)
                setShowBadge(false)
            }
            notificationManager?.createNotificationChannel(notificationChannel)
        }
    }

    private fun foregroundNotificationContent(): String = if (HttpServerUtils.safetyMeasures == 0) {
        getString(R.string.http_server_no_security_warning)
    } else {
        SettingUtils.notifyContent
    }

    private fun createNotification(content: String, largeIconResId: Int? = null, showStopButton: Boolean = false): Notification {
        val notificationIntent = Intent(this, MainActivity::class.java)
        val flags = if (Build.VERSION.SDK_INT >= 30) PendingIntent.FLAG_IMMUTABLE else PendingIntent.FLAG_UPDATE_CURRENT
        val pendingIntent = PendingIntent.getActivity(this, 0, notificationIntent, flags)

        val builder = NotificationCompat.Builder(this, FRONT_CHANNEL_ID).setContentTitle(getString(R.string.app_name)).setContentText(content).setSmallIcon(R.drawable.ic_forwarder).setContentIntent(pendingIntent).setWhen(System.currentTimeMillis())

        // 缓存复用大图标 Bitmap，避免每次更新通知重新解码资源
        val largeBitmap = if (largeIconResId != null) {
            if (largeIconResId == R.drawable.auto_task_icon_alarm) {
                alarmLargeIcon ?: BitmapFactory.decodeResource(resources, largeIconResId).also { alarmLargeIcon = it }
            } else {
                BitmapFactory.decodeResource(resources, largeIconResId)
            }
        } else {
            defaultLargeIcon ?: BitmapFactory.decodeResource(resources, R.drawable.ic_menu_frpc).also { defaultLargeIcon = it }
        }
        builder.setLargeIcon(largeBitmap)

        // 添加停止按钮（可选）
        if (showStopButton) {
            val stopIntent = Intent(this, ForegroundService::class.java).apply {
                action = ACTION_STOP_ALARM
            }
            val stopPendingIntent = PendingIntent.getService(this, 0, stopIntent, flags)
            builder.addAction(R.drawable.ic_stop, getString(R.string.stop), stopPendingIntent)
        }

        return builder.build()
    }

    private fun updateNotification(updatedContent: String, largeIconResId: Int? = null, showStopButton: Boolean = false) {
        try {
            val notification = createNotification(updatedContent, largeIconResId, showStopButton)
            notificationManager?.notify(FRONT_NOTIFY_ID, notification)
        } catch (e: Exception) {
            handleException(e, "updateNotification")
        }
    }

    private fun handleException(e: Exception, methodName: String) {
        e.printStackTrace()
        Log.e(TAG, "$methodName: $e")
        isRunning = false
    }

}
