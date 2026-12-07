package cn.ppps.forwarder.service

import android.annotation.SuppressLint
import android.app.Notification
import android.content.ComponentName
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.utils.FastForwardPipeline
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.PACKAGE_NAME
import cn.ppps.forwarder.utils.RuleAndTaskCache
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.TASK_CONDITION_APP
import com.xuexiang.xrouter.utils.TextUtils
import com.xuexiang.xutil.display.ScreenUtils
import java.util.Date

@Suppress("PrivatePropertyName", "DEPRECATION")
class NotificationService : NotificationListenerService() {

    private val TAG: String = NotificationService::class.java.simpleName

    // 缓存解析后的自动消除额外 APP 包名集合，避免每次通知 split("\n")
    @Volatile
    private var cachedCancelExtraRaw: String = ""

    @Volatile
    private var cachedCancelExtraSet: Set<String> = emptySet()

    companion object {
        @Volatile
        var isConnected: Boolean = false
    }

    override fun onListenerConnected() {
        isConnected = true
        Log.d(TAG, "onListenerConnected")
    }

    override fun onListenerDisconnected() {
        isConnected = false
        if (SettingUtils.enablePureClientMode) return
        if (!SettingUtils.enableAppNotify) return

        Log.d(TAG, "通知侦听器断开连接 - 请求重新绑定")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            requestRebind(ComponentName(this, NotificationService::class.java))
        }
    }

    @SuppressLint("DiscouragedPrivateApi")
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        try {
            if (SettingUtils.enablePureClientMode) return

            val notification = sbn?.notification ?: return
            val extras = notification.extras ?: return
            val from = sbn.packageName ?: return
            if (packageName == from || PACKAGE_NAME == from) return

            // 1. O(1) 自动消除额外 APP 通知
            val cancelExtraRaw = SettingUtils.cancelExtraAppNotify
            if (cancelExtraRaw.isNotEmpty() && getCancelExtraPackages(cancelExtraRaw).contains(from)) {
                Log.d(TAG, "自动消除额外APP通知：$from")
                cancelStatusBarNotification(sbn)
            }

            // 2. 内存极速预判：既未开启通知转发（或无启用中的 app 规则），也无启用中的 app 自动任务时直接返回
            val hasAppRules = SettingUtils.enableAppNotify && RuleAndTaskCache.hasActiveRules("app")
            val hasAppTasks = RuleAndTaskCache.hasActiveTask(TASK_CONDITION_APP)
            if (!hasAppRules && !hasAppTasks) return

            // 仅锁屏状态转发 APP 通知（当没有自动任务需要触发时可直接拦截）
            val lockScreenBlocked = SettingUtils.enableNotUserPresent && !ScreenUtils.isScreenLock()
            if (lockScreenBlocked && !hasAppTasks) return

            // 标题
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
            // 通知内容
            var text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString() ?: ""
                if (bigText.isNotEmpty()) {
                    text = bigText
                }
            }
            if (text.isEmpty() && notification.tickerText != null) {
                text = notification.tickerText.toString()
            }

            // 不处理空消息（标题跟内容都为空）
            if (TextUtils.isEmpty(title) && TextUtils.isEmpty(text)) return

            // 3. 预编译关键词黑名单过滤
            if (RuleAndTaskCache.matchesBlacklist(SettingUtils.appNotifyBlacklist, title, text)) {
                Log.d(TAG, "命中APP通知关键词黑名单，跳过转发。title=$title")
                return
            }

            val uid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) sbn.uid else 0
            val msgInfo = MsgInfo("app", from, text, Date(), title, -1, 0, 0, uid)

            // 4. 在内存中一次性完成规则匹配（同时服务于自动消除通知和下游直通转发，消除原先的双倍 DB 查询与 99% 无效通知入队）
            val matchedRules: List<Rule> = if (hasAppRules && !lockScreenBlocked) {
                val rules = RuleAndTaskCache.getActiveRules("app", "SIM0")
                rules.filter { it.checkMsg(msgInfo) }
            } else {
                emptyList()
            }

            if (SettingUtils.enableCancelAppNotify && matchedRules.isNotEmpty()) {
                Log.d(TAG, "命中转发规则，自动消除通知：$from")
                cancelStatusBarNotification(sbn)
            }

            // 未命中任何转发规则且无 APP 自动任务时，0 IO、0 协程直接丢弃！
            if (matchedRules.isEmpty() && !hasAppTasks) return

            Log.d(TAG, "Matched ${matchedRules.size} rules for $from, dispatching FastForwardPipeline")
            FastForwardPipeline.enqueue(msgInfo, preMatchedRules = matchedRules)
        } catch (e: Exception) {
            Log.e(TAG, "Parsing Notification failed: ${e.message}")
        }
    }

    private fun getCancelExtraPackages(raw: String): Set<String> {
        if (raw == cachedCancelExtraRaw) return cachedCancelExtraSet
        val parsed = raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toHashSet()
        cachedCancelExtraSet = parsed
        cachedCancelExtraRaw = raw
        return parsed
    }

    private fun cancelStatusBarNotification(sbn: StatusBarNotification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cancelNotification(sbn.key)
        } else {
            cancelNotification(sbn.packageName, sbn.tag, sbn.id)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        Log.d(TAG, "Removed Package Name : ${sbn?.packageName}")
    }
}
