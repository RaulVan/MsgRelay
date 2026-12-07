package cn.ppps.forwarder.utils

import android.content.BroadcastReceiver
import android.content.Context
import android.os.PowerManager
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import cn.ppps.forwarder.App
import cn.ppps.forwarder.R
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.database.entity.Logs
import cn.ppps.forwarder.database.entity.Msg
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.entity.TaskSetting
import cn.ppps.forwarder.utils.task.ConditionUtils
import cn.ppps.forwarder.workers.ActionWorker
import com.xuexiang.xutil.resource.ResUtils
import com.xuexiang.xutil.security.CipherUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * 内存直通转发流水线
 *
 * 替代原版 "Receiver -> WorkManager(SendWorker) -> WorkManager(SendLogicWorker) -> N * WorkManager(UpdateLogsWorker)"，
 * 将单条消息的本地匹配与调度延迟从百毫秒~秒级（十余次 SQLite 事务）压缩至毫秒内（纯内存匹配 + 单次落库）。
 */
object FastForwardPipeline {

    private const val TAG = "FastForwardPipeline"
    private const val WAKELOCK_TIMEOUT_MS = 15_000L

    // 限制并发处理度，避免突发消息风暴占满 IO 线程池
    private val concurrencySemaphore = Semaphore(8)

    // 在途任务计数，归零时立即释放短时 WakeLock，兼顾锁屏即时送达与零多余耗电
    private val inFlightCount = AtomicInteger(0)

    @Volatile
    private var wakeLock: PowerManager.WakeLock? = null

    private val wakeLockMonitor = Any()

    fun acquireFlight() {
        if (inFlightCount.getAndIncrement() == 0) {
            synchronized(wakeLockMonitor) {
                try {
                    val wl = wakeLock ?: run {
                        val pm = App.context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                        pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SmsForwarder:FastForward")?.apply {
                            setReferenceCounted(false)
                        }?.also { wakeLock = it }
                    }
                    wl?.acquire(WAKELOCK_TIMEOUT_MS)
                } catch (e: Exception) {
                    Log.w(TAG, "Acquire short WakeLock failed: ${e.message}")
                }
            }
        }
    }

    fun releaseFlight() {
        val remaining = inFlightCount.decrementAndGet()
        if (remaining <= 0) {
            if (remaining < 0) inFlightCount.set(0)
            synchronized(wakeLockMonitor) {
                try {
                    if (inFlightCount.get() == 0 && wakeLock?.isHeld == true) {
                        wakeLock?.release()
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * 异步投递消息到内存直通流水线
     *
     * @param pendingResult 可选的 BroadcastReceiver.PendingResult，处理完成后自动 finish()
     * @param preMatchedRules 若上游（如 NotificationService）已完成内存规则匹配，直接传入避免二次匹配
     */
    fun enqueue(
        msgInfo: MsgInfo,
        pendingResult: BroadcastReceiver.PendingResult? = null,
        preMatchedRules: List<Rule>? = null,
    ) {
        val app = runCatching { App.context as? App }.getOrNull()
        if (app == null) {
            pendingResult?.finish()
            return
        }

        acquireFlight()
        app.applicationScope.launch(Dispatchers.IO) {
            try {
                concurrencySemaphore.withPermit {
                    process(msgInfo, preMatchedRules)
                }
            } catch (e: Exception) {
                Log.e(TAG, "enqueue process error: ${e.message}", e)
            } finally {
                try {
                    pendingResult?.finish()
                } catch (_: Exception) {
                }
                releaseFlight()
            }
        }
    }

    /**
     * 核心处理逻辑（也可供保留的 SendWorker 兜底调用）
     */
    suspend fun process(msgInfo: MsgInfo, preMatchedRules: List<Rule>? = null): Boolean = withContext(Dispatchers.IO) {
        try {
            // 卡槽id：-1=获取失败、0=卡槽1、1=卡槽2，Rule 表里存的是 SIM0/SIM1/SIM2
            val simSlot = "SIM" + (msgInfo.simSlot + 1)

            // 1. 自动任务触发检查（无启用任务时内存 O(1) 跳过）
            autoTaskProcess(msgInfo, simSlot)

            // 2. 全局免打扰(禁用转发)时间段
            var isSilentPeriod = false
            if (SettingUtils.silentPeriodStart != SettingUtils.silentPeriodEnd) {
                isSilentPeriod = DataProvider.isCurrentTimeInPeriod(SettingUtils.silentPeriodStart, SettingUtils.silentPeriodEnd)
                if (isSilentPeriod && !SettingUtils.enableSilentPeriodLogs) {
                    Log.d(TAG, "全局免打扰时间段，跳过转发")
                    return@withContext false
                }
            }

            // 3. 内存 LruCache 极速重复消息过滤（避免每次读写并重写磁盘 *.history.xml）
            val duplicateMessagesLimits = SettingUtils.duplicateMessagesLimits * 1000L
            if (duplicateMessagesLimits > 0L) {
                val key = CipherUtils.md5(msgInfo.type + msgInfo.from + msgInfo.content)
                if (RuleAndTaskCache.isDuplicateAndRecord(key, System.currentTimeMillis(), duplicateMessagesLimits)) {
                    Log.d(TAG, "命中内存重复消息过滤，跳过转发")
                    return@withContext false
                }
            }

            // 4. 内存热缓存规则匹配
            val ruleListMatched: List<Rule> = preMatchedRules ?: run {
                val candidateRules = RuleAndTaskCache.getActiveRules(msgInfo.type, simSlot)
                if (candidateRules.isEmpty()) return@withContext false
                candidateRules.filter { it.checkMsg(msgInfo) }
            }

            if (ruleListMatched.isEmpty()) {
                return@withContext false
            }

            // 5. 写入 Msg 与初始 Logs 并直通发起通道请求
            val msg = Msg(
                0,
                msgInfo.type,
                msgInfo.from,
                msgInfo.content,
                msgInfo.simSlot,
                msgInfo.simInfo,
                msgInfo.subId,
                msgInfo.callType,
                msgInfo.date
            )
            val msgId = Core.msg.insert(msg)
            val silentTip by lazy { ResUtils.getString(R.string.silent_time_period) }

            for (rule in ruleListMatched) {
                if (rule.senderList.isEmpty()) continue
                val firstSender = rule.senderList[0]
                if (isSilentPeriod) {
                    val log = Logs(0, msgInfo.type, msgId, rule.id, firstSender.id, 0, silentTip)
                    Core.logs.insert(log)
                    continue
                }
                SendUtils.dispatchRuleSenders(msgInfo, rule, msgId)
            }
            return@withContext true
        } catch (e: Exception) {
            Log.e(TAG, "FastForwardPipeline process error: ${e.message}", e)
            return@withContext false
        }
    }

    private fun autoTaskProcess(msgInfo: MsgInfo, simSlot: String) {
        val conditionType = when (msgInfo.type) {
            "app" -> TASK_CONDITION_APP
            "call" -> TASK_CONDITION_CALL
            else -> TASK_CONDITION_SMS
        }

        if (!RuleAndTaskCache.hasActiveTask(conditionType)) return
        val taskList = RuleAndTaskCache.getActiveTasks(conditionType)
        if (taskList.isEmpty()) return

        var msgInfoJsonCache: String? = null
        for (task in taskList) {
            val conditionList = RuleAndTaskCache.GSON.fromJson(task.conditions, Array<TaskSetting>::class.java)?.toMutableList()
            if (conditionList.isNullOrEmpty()) continue

            val firstCondition = conditionList.firstOrNull() ?: continue
            val ruleSetting = RuleAndTaskCache.GSON.fromJson(firstCondition.setting, Rule::class.java) ?: continue

            if (ruleSetting.simSlot != CHECK_SIM_SLOT_ALL && simSlot != ruleSetting.simSlot) continue
            if (!ruleSetting.checkMsg(msgInfo)) continue
            if (!ConditionUtils.checkCondition(task.id, conditionList)) continue

            val msgJson = msgInfoJsonCache ?: RuleAndTaskCache.GSON.toJson(msgInfo).also { msgInfoJsonCache = it }
            val actionData = Data.Builder()
                .putLong(TaskWorker.TASK_ID, task.id)
                .putString(TaskWorker.TASK_ACTIONS, task.actions)
                .putString(TaskWorker.MSG_INFO, msgJson)
                .build()
            val actionRequest = OneTimeWorkRequestBuilder<ActionWorker>().setInputData(actionData).build()
            WorkManager.getInstance(App.context).enqueue(actionRequest)
        }
    }
}
