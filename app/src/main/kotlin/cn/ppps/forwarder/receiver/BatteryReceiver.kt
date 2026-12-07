package cn.ppps.forwarder.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.RuleAndTaskCache
import cn.ppps.forwarder.utils.TASK_CONDITION_BATTERY
import cn.ppps.forwarder.utils.TASK_CONDITION_CHARGE
import cn.ppps.forwarder.utils.TaskWorker
import cn.ppps.forwarder.utils.task.TaskUtils
import cn.ppps.forwarder.workers.BatteryWorker

@Suppress("PrivatePropertyName")
class BatteryReceiver : BroadcastReceiver() {

    private val TAG: String = BatteryReceiver::class.java.simpleName

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent?.action != Intent.ACTION_BATTERY_CHANGED) return

        // 纯内存记录数值快照（<1μs，零字符串拼接、零 SharedPreferences 磁盘写入）
        val levelNew = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0)
        val levelOld = TaskUtils.batteryLevel
        val isLevelChanged = levelNew != levelOld
        TaskUtils.batteryLevel = levelNew

        val scale: Int = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        TaskUtils.batteryScale = scale
        TaskUtils.batteryPct = levelNew.toFloat() / scale.toFloat() * 100f

        val pluggedNew: Int = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
        val pluggedOld = TaskUtils.batteryPlugged
        val isPluggedChanged = pluggedNew != pluggedOld
        TaskUtils.batteryPlugged = pluggedNew

        val statusNew: Int = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val statusOld = TaskUtils.batteryStatus
        val isStatusChanged = statusNew != statusOld
        TaskUtils.batteryStatus = statusNew

        val voltage: Int = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
        TaskUtils.batteryVoltage = voltage

        // EXTRA_TEMPERATURE 单位为 0.1℃，保留原始值供精确格式化，同时换算整数 ℃ 供任务条件判断
        val tempRaw: Int = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
        TaskUtils.batteryTemperatureRaw = tempRaw
        val temperature: Int = tempRaw / 10
        TaskUtils.batteryTemperature = temperature

        val healthNew: Int = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
        val healthOld = TaskUtils.batteryHealth
        val isHealthChanged = healthNew != healthOld
        TaskUtils.batteryHealth = healthNew

        // 1. 电量百分比改变：仅当存在启用中的"电量提醒"自动任务时才入队，消除无任务空转
        if (isLevelChanged && levelOld > 0 && RuleAndTaskCache.hasActiveTask(TASK_CONDITION_BATTERY)) {
            Log.d(TAG, "电量改变: $levelOld -> $levelNew")
            val request = OneTimeWorkRequestBuilder<BatteryWorker>().setInputData(
                workDataOf(
                    TaskWorker.CONDITION_TYPE to TASK_CONDITION_BATTERY,
                    "status" to statusNew,
                    "level_new" to levelNew,
                    "level_old" to levelOld,
                )
            ).build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "BatteryLevelTask",
                ExistingWorkPolicy.REPLACE,
                request
            )
        }

        // 2. 充电状态改变：仅当存在启用中的"充电状态"自动任务时才入队，且移除原版主线程 .get() 阻塞查询
        if ((isPluggedChanged || isStatusChanged || isHealthChanged)
            && statusOld != -1
            && RuleAndTaskCache.hasActiveTask(TASK_CONDITION_CHARGE)
        ) {
            Log.d(TAG, "充电状态改变")
            val inputData = workDataOf(
                TaskWorker.CONDITION_TYPE to TASK_CONDITION_CHARGE,
                "status_new" to statusNew,
                "status_old" to statusOld,
                "plugged_new" to pluggedNew,
                "plugged_old" to pluggedOld,
                "health_new" to healthNew,
                "health_old" to healthOld,
                "voltage" to voltage,
                "temperature" to temperature,
            )
            val uniqueKey = "BatteryChargeTask_${statusNew}_${pluggedNew}_${healthNew}"
            val request = OneTimeWorkRequestBuilder<BatteryWorker>()
                .setInputData(inputData)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                uniqueKey,
                ExistingWorkPolicy.KEEP,
                request
            )
        }
    }
}
