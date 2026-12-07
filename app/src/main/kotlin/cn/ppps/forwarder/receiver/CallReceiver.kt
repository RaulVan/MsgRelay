package cn.ppps.forwarder.receiver

import android.content.Context
import cn.ppps.forwarder.App
import cn.ppps.forwarder.App.Companion.CALL_TYPE_MAP
import cn.ppps.forwarder.R
import cn.ppps.forwarder.entity.CallInfo
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.utils.FastForwardPipeline
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.PhoneUtils
import cn.ppps.forwarder.utils.RuleAndTaskCache
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.TASK_CONDITION_CALL
import com.xuexiang.xrouter.utils.TextUtils
import com.xuexiang.xutil.resource.ResUtils.getString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Date

open class CallReceiver : PhoneStateReceiver() {

    companion object {
        private val TAG = CallReceiver::class.java.simpleName
        const val ACTION_OUT = "android.intent.action.NEW_OUTGOING_CALL"
        const val EXTRA_PHONE_NUMBER = "android.intent.extra.PHONE_NUMBER"
    }

    //来电提醒
    override fun onIncomingCallReceived(context: Context, number: String?, start: Date) {
        Log.d(TAG, "onIncomingCallReceived：$number")
        dispatchCallNoticeAsync(4, number)
    }

    //来电接通
    override fun onIncomingCallAnswered(context: Context, number: String?, start: Date) {
        Log.d(TAG, "onIncomingCallAnswered：$number")
        dispatchCallNoticeAsync(5, number)
    }

    //来电挂机
    override fun onIncomingCallEnded(context: Context, number: String?, start: Date, end: Date) {
        Log.d(TAG, "onIncomingCallEnded：$number")
        dispatchCallEndedAsync(1, number)
    }

    //去电拨出
    override fun onOutgoingCallStarted(context: Context, number: String?, start: Date) {
        Log.d(TAG, "onOutgoingCallStarted：$number")
        dispatchCallNoticeAsync(6, number)
    }

    //去电挂机
    override fun onOutgoingCallEnded(context: Context, number: String?, start: Date, end: Date) {
        Log.d(TAG, "onOutgoingCallEnded：$number")
        dispatchCallEndedAsync(2, number)
    }

    //未接来电
    override fun onMissedCall(context: Context, number: String?, start: Date) {
        Log.d(TAG, "onMissedCall：$number")
        dispatchCallEndedAsync(3, number)
    }

    private fun isCallTypeEnabled(callType: Int): Boolean {
        return when (callType) {
            1 -> SettingUtils.enableCallType1
            2 -> SettingUtils.enableCallType2
            3 -> SettingUtils.enableCallType3
            4 -> SettingUtils.enableCallType4
            5 -> SettingUtils.enableCallType5
            6 -> SettingUtils.enableCallType6
            else -> false
        }
    }

    private fun dispatchCallNoticeAsync(callType: Int, phoneNumber: String?) {
        if (TextUtils.isEmpty(phoneNumber)) return
        if (!isCallTypeEnabled(callType)) {
            Log.d(TAG, "未开启该类型转发，type=$callType")
            return
        }
        if (!RuleAndTaskCache.hasActiveRules("call") && !RuleAndTaskCache.hasActiveTask(TASK_CONDITION_CALL)) return

        val app = runCatching { App.context as? App }.getOrNull() ?: return
        val pendingResult = runCatching { goAsync() }.getOrNull()
        FastForwardPipeline.acquireFlight()
        app.applicationScope.launch(Dispatchers.IO) {
            try {
                val msgInfo = buildNoticeMsgInfo(callType, phoneNumber!!)
                FastForwardPipeline.process(msgInfo)
            } catch (e: Exception) {
                Log.e(TAG, "dispatchCallNoticeAsync error: ${e.message}", e)
            } finally {
                runCatching { pendingResult?.finish() }
                FastForwardPipeline.releaseFlight()
            }
        }
    }

    /**
     * 挂机/未接通话记录异步延迟读取：彻底消除原版在主线程广播中 Thread.sleep(1000) + ContentResolver 阻塞导致的卡顿/ANR
     */
    private fun dispatchCallEndedAsync(callType: Int, phoneNumber: String?) {
        if (!isCallTypeEnabled(callType)) {
            Log.d(TAG, "未开启该类型转发，type=$callType")
            return
        }
        if (!RuleAndTaskCache.hasActiveRules("call") && !RuleAndTaskCache.hasActiveTask(TASK_CONDITION_CALL)) return

        val app = runCatching { App.context as? App }.getOrNull() ?: return
        val pendingResult = runCatching { goAsync() }.getOrNull()
        FastForwardPipeline.acquireFlight()
        app.applicationScope.launch(Dispatchers.IO) {
            try {
                // 在 IO 协程非阻塞等待系统写入通话记录数据库
                delay(1000L)
                val callInfo: CallInfo? = PhoneUtils.getLastCallInfo(callType, phoneNumber)
                Log.d(TAG, "callType = $callType, phoneNumber = $phoneNumber, callInfo = $callInfo")

                if (callInfo?.number == null) {
                    if (!phoneNumber.isNullOrEmpty()) {
                        FastForwardPipeline.process(buildNoticeMsgInfo(callType, phoneNumber))
                    }
                    return@launch
                }

                if (!isCallTypeEnabled(callInfo.type)) return@launch

                val simSlot = callInfo.simId
                val simInfo = when (simSlot) {
                    0 -> "SIM1_" + SettingUtils.extraSim1
                    1 -> "SIM2_" + SettingUtils.extraSim2
                    else -> ""
                }

                if (TextUtils.isEmpty(callInfo.name)) {
                    callInfo.name = RuleAndTaskCache.getCachedContactName(phoneNumber ?: callInfo.number) {
                        val contacts = PhoneUtils.getContactByNumber(phoneNumber ?: callInfo.number)
                        if (contacts.isNotEmpty()) contacts[0].name else getString(R.string.unknown_number)
                    }
                }

                val msgInfo = MsgInfo("call", callInfo.number, PhoneUtils.getCallMsg(callInfo), Date(), simInfo, simSlot, callInfo.subId, callType)
                FastForwardPipeline.process(msgInfo)
            } catch (e: Exception) {
                Log.e(TAG, "dispatchCallEndedAsync error: ${e.message}", e)
            } finally {
                runCatching { pendingResult?.finish() }
                FastForwardPipeline.releaseFlight()
            }
        }
    }

    private fun buildNoticeMsgInfo(callType: Int, phoneNumber: String): MsgInfo {
        val contactName = RuleAndTaskCache.getCachedContactName(phoneNumber) {
            val contacts = PhoneUtils.getContactByNumber(phoneNumber)
            if (contacts.isNotEmpty()) contacts[0].name else getString(R.string.unknown_number)
        }
        val msg = StringBuilder(64)
            .append(getString(R.string.contact)).append(contactName).append('\n')
            .append(getString(R.string.mandatory_type))
            .append(CALL_TYPE_MAP[callType.toString()] ?: getString(R.string.unknown_call))
            .toString()
        return MsgInfo("call", phoneNumber, msg, Date(), "", -1, 0, callType)
    }
}
