package cn.ppps.forwarder.utils

import android.annotation.SuppressLint
import cn.ppps.forwarder.App
import cn.ppps.forwarder.R
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.database.entity.Logs
import cn.ppps.forwarder.database.entity.MsgAndLogs
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.entity.setting.BarkSetting
import cn.ppps.forwarder.entity.setting.DingtalkGroupRobotSetting
import cn.ppps.forwarder.entity.setting.DingtalkInnerRobotSetting
import cn.ppps.forwarder.entity.setting.EmailSetting
import cn.ppps.forwarder.entity.setting.FeishuAppSetting
import cn.ppps.forwarder.entity.setting.FeishuSetting
import cn.ppps.forwarder.entity.setting.GotifySetting
import cn.ppps.forwarder.entity.setting.PushplusSetting
import cn.ppps.forwarder.entity.setting.ServerchanSetting
import cn.ppps.forwarder.entity.setting.SmsSetting
import cn.ppps.forwarder.entity.setting.SocketSetting
import cn.ppps.forwarder.entity.setting.TelegramSetting
import cn.ppps.forwarder.entity.setting.UrlSchemeSetting
import cn.ppps.forwarder.entity.setting.WebhookSetting
import cn.ppps.forwarder.entity.setting.WpushSetting
import cn.ppps.forwarder.entity.setting.WeworkAgentSetting
import cn.ppps.forwarder.entity.setting.WeworkRobotSetting
import cn.ppps.forwarder.entity.setting.WxpusherSetting
import cn.ppps.forwarder.utils.sender.BarkUtils
import cn.ppps.forwarder.utils.sender.DingtalkGroupRobotUtils
import cn.ppps.forwarder.utils.sender.DingtalkInnerRobotUtils
import cn.ppps.forwarder.utils.sender.EmailUtils
import cn.ppps.forwarder.utils.sender.FeishuAppUtils
import cn.ppps.forwarder.utils.sender.FeishuUtils
import cn.ppps.forwarder.utils.sender.GotifyUtils
import cn.ppps.forwarder.utils.sender.PushplusUtils
import cn.ppps.forwarder.utils.sender.ServerchanUtils
import cn.ppps.forwarder.utils.sender.SmsUtils
import cn.ppps.forwarder.utils.sender.SocketUtils
import cn.ppps.forwarder.utils.sender.TelegramUtils
import cn.ppps.forwarder.utils.sender.UrlSchemeUtils
import cn.ppps.forwarder.utils.sender.WebhookUtils
import cn.ppps.forwarder.utils.sender.WpushUtils
import cn.ppps.forwarder.utils.sender.WeworkAgentUtils
import cn.ppps.forwarder.utils.sender.WeworkRobotUtils
import cn.ppps.forwarder.utils.sender.WxpusherUtils
import com.google.gson.Gson
import com.jeremyliao.liveeventbus.LiveEventBus
import com.xuexiang.xutil.resource.ResUtils.getString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

object SendUtils {
    private const val TAG = "SendUtils"
    private const val SENDER_LOGIC_PARALLEL_DISPATCHED = "ParallelDispatched"

    // 内存聚合请求追踪缓冲（logId -> 请求/响应完整轨迹），避免每次 log() 触发 UpdateLogsWorker 写 SQLite
    private val logTraceBuffers = ConcurrentHashMap<Long, StringBuilder>()
    private val http2xxOverrides = ConcurrentHashMap<Long, String>()

    fun appendLogTrace(logId: Long, message: String) {
        if (logId <= 0L || message.isEmpty()) return
        val sb = logTraceBuffers.computeIfAbsent(logId) { StringBuilder(256) }
        synchronized(sb) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(message)
        }
    }

    fun markHttp2xxSuccess(logId: Long, statusMessage: String) {
        if (logId <= 0L) return
        http2xxOverrides[logId] = statusMessage
    }

    /**
     * 供单元测试与清理读取缓冲状态
     */
    internal fun consumeMergedLogPayload(logId: Long, status: Int, response: String): Pair<Int, String> {
        val trace = logTraceBuffers.remove(logId)?.let { synchronized(it) { it.toString() } }
        val http2xxMsg = http2xxOverrides.remove(logId)

        val finalStatus: Int
        val finalResp: String
        if (status == 0 && http2xxMsg != null && (response.isBlank() || response.contains("null", ignoreCase = true) || response.contains("204"))) {
            finalStatus = 2
            finalResp = http2xxMsg
        } else {
            finalStatus = status
            finalResp = if (response.isEmpty() && http2xxMsg != null) http2xxMsg else response
        }

        val timestampSuffix = "\nAt ${RuleAndTaskCache.formatDate(Date())}"
        val merged = if (!trace.isNullOrEmpty()) {
            "$trace\n--------------------\n$finalResp$timestampSuffix"
        } else {
            "$finalResp$timestampSuffix"
        }
        return finalStatus to merged
    }

    //重新匹配规则并发送消息
    fun rematchSendMsg(item: MsgAndLogs) {
        val msgInfo = MsgInfo(item.msg.type, item.msg.from, item.msg.content, item.msg.time, item.msg.simInfo, item.msg.simSlot, item.msg.subId)
        Log.d(TAG, "rematchSendMsg: $msgInfo")
        FastForwardPipeline.enqueue(msgInfo)
    }

    //重试发送消息
    fun retrySendMsg(logId: Long) {
        val app = runCatching { App.context as? App }.getOrNull()
        val task: suspend () -> Unit = {
            val item = Core.logs.getOne(logId)
            val msgInfo = MsgInfo(item.msg.type, item.msg.from, item.msg.content, item.msg.time, item.msg.simInfo, item.msg.simSlot, item.msg.subId)
            var senderIndex = 0
            for ((idx, sender) in item.rule.senderList.withIndex()) {
                if (item.logs.senderId == sender.id) {
                    senderIndex = idx
                    break
                }
            }
            val rule = item.rule.copy(senderLogic = SENDER_LOGIC_RETRY)
            sendMsgSender(msgInfo, rule, senderIndex, logId, item.msg.id)
        }
        if (app != null) {
            app.applicationScope.launch(Dispatchers.IO) { task() }
        }
    }

    /**
     * 按规则策略分发单通道或多通道：
     * - SENDER_LOGIC_ALL 且配置了多个通道时：并行发起所有通道请求，总耗时降至单个最慢通道耗时；
     * - UntilFail / UntilSuccess 或单通道时：从第 0 个通道启动，后续在内存协程内 0ms 串行接力。
     */
    suspend fun dispatchRuleSenders(msgInfo: MsgInfo, rule: Rule, msgId: Long) {
        val senders = rule.senderList
        if (senders.isEmpty()) return

        if (rule.senderLogic == SENDER_LOGIC_ALL && senders.size > 1) {
            val parallelRule = rule.copy(senderLogic = SENDER_LOGIC_PARALLEL_DISPATCHED)
            val app = runCatching { App.context as? App }.getOrNull()
            for ((index, sender) in senders.withIndex()) {
                val logId = Core.logs.insert(Logs(0, msgInfo.type, msgId, rule.id, sender.id))
                if (app != null) {
                    app.applicationScope.launch(Dispatchers.IO) {
                        sendMsgSender(msgInfo, parallelRule, index, logId, msgId)
                    }
                } else {
                    sendMsgSender(msgInfo, parallelRule, index, logId, msgId)
                }
            }
        } else {
            val logId = Core.logs.insert(Logs(0, msgInfo.type, msgId, rule.id, senders[0].id))
            sendMsgSender(msgInfo, rule, 0, logId, msgId)
        }
    }

    //匹配发送通道发送消息
    @SuppressLint("SimpleDateFormat")
    fun sendMsgSender(msgInfo: MsgInfo, rule: Rule, senderIndex: Int = 0, logId: Long = 0L, msgId: Long = 0L) {
        try {
            val sender = rule.senderList[senderIndex]
            if (sender.status != 1) {
                Log.d(TAG, "sender = $sender is disabled")
                updateLogs(logId, 0, getString(R.string.sender_disabled))
                senderLogic(0, msgInfo, rule, senderIndex, msgId)
                return
            }

            //免打扰(禁用转发)：日期段 与 时间段 为「与」关系，且至少配置一项才生效
            val silentDayOfWeek = if (rule.silentDayOfWeek.isEmpty()) {
                emptyList()
            } else {
                rule.silentDayOfWeek.split(",").mapNotNull { it.trim().toIntOrNull() }
            }
            val dayConfigured = silentDayOfWeek.isNotEmpty()
            val periodConfigured = rule.silentPeriodStart != rule.silentPeriodEnd
            if (dayConfigured || periodConfigured) {
                val dayMatched = !dayConfigured || silentDayOfWeek.contains(Calendar.getInstance().get(Calendar.DAY_OF_WEEK))
                val periodMatched = !periodConfigured || DataProvider.isCurrentTimeInPeriod(rule.silentPeriodStart, rule.silentPeriodEnd)
                if (dayMatched && periodMatched) {
                    Log.d(TAG, "规则级免打扰时间段，跳过通道发送")
                    updateLogs(logId, 0, getString(R.string.silent_time_period))
                    senderLogic(0, msgInfo, rule, senderIndex, msgId)
                    return
                }
            }

            when (sender.type) {
                TYPE_DINGTALK_GROUP_ROBOT -> {
                    val settingVo = RuleAndTaskCache.getParsedSenderSetting(sender, DingtalkGroupRobotSetting::class.java)
                    DingtalkGroupRobotUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_EMAIL -> {
                    // EmailUtils 内部会按邮箱类型拼接修改 setting.fromEmail/host，每次反序列化新副本保证幂等安全
                    val settingVo = RuleAndTaskCache.GSON.fromJson(sender.jsonSetting, EmailSetting::class.java)
                    EmailUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_BARK -> {
                    // BarkUtils 加密时会生成随机 setting.iv，使用 copy() 避免并发共享可变字段
                    val settingVo = RuleAndTaskCache.getParsedSenderSetting(sender, BarkSetting::class.java).copy()
                    BarkUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_WEBHOOK -> {
                    val settingVo = RuleAndTaskCache.getParsedSenderSetting(sender, WebhookSetting::class.java)
                    WebhookUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_WEWORK_ROBOT -> {
                    val settingVo = RuleAndTaskCache.getParsedSenderSetting(sender, WeworkRobotSetting::class.java)
                    WeworkRobotUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_WEWORK_AGENT -> {
                    val settingVo = RuleAndTaskCache.getParsedSenderSetting(sender, WeworkAgentSetting::class.java)
                    WeworkAgentUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_SERVERCHAN -> {
                    val settingVo = RuleAndTaskCache.getParsedSenderSetting(sender, ServerchanSetting::class.java)
                    ServerchanUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_TELEGRAM -> {
                    val settingVo = RuleAndTaskCache.getParsedSenderSetting(sender, TelegramSetting::class.java)
                    TelegramUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_SMS -> {
                    val settingVo = RuleAndTaskCache.getParsedSenderSetting(sender, SmsSetting::class.java)
                    SmsUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_FEISHU -> {
                    val settingVo = RuleAndTaskCache.getParsedSenderSetting(sender, FeishuSetting::class.java)
                    FeishuUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_PUSHPLUS -> {
                    val settingVo = RuleAndTaskCache.getParsedSenderSetting(sender, PushplusSetting::class.java)
                    PushplusUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_GOTIFY -> {
                    val settingVo = RuleAndTaskCache.getParsedSenderSetting(sender, GotifySetting::class.java)
                    GotifyUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_DINGTALK_INNER_ROBOT -> {
                    val settingVo = RuleAndTaskCache.getParsedSenderSetting(sender, DingtalkInnerRobotSetting::class.java)
                    DingtalkInnerRobotUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_FEISHU_APP -> {
                    val settingVo = RuleAndTaskCache.getParsedSenderSetting(sender, FeishuAppSetting::class.java)
                    FeishuAppUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_URL_SCHEME -> {
                    val settingVo = RuleAndTaskCache.getParsedSenderSetting(sender, UrlSchemeSetting::class.java)
                    UrlSchemeUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_SOCKET -> {
                    val settingVo = RuleAndTaskCache.getParsedSenderSetting(sender, SocketSetting::class.java)
                    SocketUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_WXPUSHER -> {
                    val settingVo = RuleAndTaskCache.getParsedSenderSetting(sender, WxpusherSetting::class.java)
                    WxpusherUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_WPUSH -> {
                    val settingVo = RuleAndTaskCache.getParsedSenderSetting(sender, WpushSetting::class.java)
                    WpushUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                else -> {
                    updateLogs(logId, 0, getString(R.string.unknown_sender))
                    senderLogic(0, msgInfo, rule, senderIndex, msgId)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "sendMsgSender: ${e.message}", e)
            updateLogs(logId, 0, e.message.toString())
            senderLogic(0, msgInfo, rule, senderIndex, msgId)
        }
    }

    //发送通道执行逻辑：ALL=全部执行, UntilFail=失败即终止, UntilSuccess=成功即终止, Retry=重试发送
    fun senderLogic(status: Int, msgInfo: MsgInfo, rule: Rule?, senderIndex: Int = 0, msgId: Long = 0L) {
        if (rule == null || rule.senderLogic == SENDER_LOGIC_RETRY || rule.senderLogic == SENDER_LOGIC_PARALLEL_DISPATCHED) return

        val shouldContinue = senderIndex < rule.senderList.count() - 1 && (
                rule.senderLogic == SENDER_LOGIC_ALL
                        || (status == 2 && rule.senderLogic == SENDER_LOGIC_UNTIL_FAIL)
                        || (status == 0 && rule.senderLogic == SENDER_LOGIC_UNTIL_SUCCESS)
                )
        if (!shouldContinue) return

        val nextIndex = senderIndex + 1
        val app = runCatching { App.context as? App }.getOrNull()
        if (app != null) {
            // 直接在内存协程内 0ms 接力下一通道，消除 SendLogicWorker 的 JSON 序列化与 WorkManager 调度开销
            app.applicationScope.launch(Dispatchers.IO) {
                var nextLogId = 0L
                if (msgId > 0 && rule.id > 0) {
                    val nextSender = rule.senderList[nextIndex]
                    nextLogId = Core.logs.insert(Logs(0, rule.type, msgId, rule.id, nextSender.id))
                } else if (msgId == -1L) {
                    nextLogId = -1L
                }
                sendMsgSender(msgInfo, rule, nextIndex, nextLogId, msgId)
            }
        }
    }

    //更新转发日志状态（内存合并轨迹 + 单次 IO 协程数据库 UPDATE）
    fun updateLogs(logId: Long?, status: Int, response: String) {
        // 自动任务无需弹吐司或写转发日志
        if (logId == -1L) return

        // status == -1 代表请求过程中的增量追踪日志，仅写入内存缓冲，不写 SQLite
        if (status == -1) {
            if (logId != null && logId > 0L) {
                appendLogTrace(logId, response)
            }
            return
        }

        // 测试通道/规则弹窗没有数据库记录 ID，通过事件总线弹出结果提示
        if (logId == null || logId == 0L) {
            if (status == 2) {
                LiveEventBus.get(EVENT_TOAST_SUCCESS, String::class.java).post(getString(R.string.request_succeeded))
            } else if (status == 0) {
                LiveEventBus.get(EVENT_TOAST_ERROR, String::class.java).post(getString(R.string.request_failed) + response)
            }
            return
        }

        val (finalStatus, mergedResponse) = consumeMergedLogPayload(logId, status, response)
        val app = runCatching { App.context as? App }.getOrNull()
        if (app != null) {
            app.applicationScope.launch(Dispatchers.IO) {
                try {
                    Core.logs.updateStatus(logId, finalStatus, mergedResponse)
                } catch (e: Exception) {
                    Log.e(TAG, "updateLogs DB error: ${e.message}", e)
                }
            }
        } else {
            Core.logs.updateStatus(logId, finalStatus, mergedResponse)
        }
    }
}
