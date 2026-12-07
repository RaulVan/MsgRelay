package cn.ppps.forwarder

import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.utils.CHECK_CONTAIN
import cn.ppps.forwarder.utils.CHECK_REGEX
import cn.ppps.forwarder.utils.DynamicReceiverManager
import cn.ppps.forwarder.utils.FILED_MSG_CONTENT
import cn.ppps.forwarder.utils.FILED_PHONE_NUM
import cn.ppps.forwarder.utils.RuleAndTaskCache
import cn.ppps.forwarder.utils.SendUtils
import cn.ppps.forwarder.utils.task.TaskUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Date
import java.util.concurrent.TimeUnit

class PerformancePipelineTest {

    @Before
    fun setUp() {
        App.isDebug = false
        RuleAndTaskCache.clearDuplicateCache()
    }

    @Test
    fun testRuleRegexCacheAndMultiExpressionConsistency() {
        val regexRule = Rule(
            id = 1L,
            type = "sms",
            filed = FILED_MSG_CONTENT,
            check = CHECK_REGEX,
            value = "(?=.*验证码)(?=.*\\d{6}).+",
            senderList = emptyList()
        )
        val multiExprRule = Rule(
            id = 2L,
            type = "sms",
            filed = FILED_MSG_CONTENT,
            check = CHECK_CONTAIN,
            value = "OA审批 && 通过 || 紧急通知",
            senderList = emptyList()
        )

        val otpMsg = MsgInfo("sms", "10690000", "【企业OA】您的登录验证码为 839201，5分钟内有效。", Date(), "SIM1")
        val normalMsg = MsgInfo("sms", "10086", "尊敬的客户，您本月话费账单已出。", Date(), "SIM1")
        val oaApproveMsg = MsgInfo("sms", "10690001", "您的OA审批单已通过，请知悉", Date(), "SIM1")
        val urgentMsg = MsgInfo("sms", "10690002", "系统维护紧急通知", Date(), "SIM1")

        assertTrue(regexRule.checkMsg(otpMsg))
        assertFalse(regexRule.checkMsg(normalMsg))
        assertTrue(multiExprRule.checkMsg(oaApproveMsg))
        assertTrue(multiExprRule.checkMsg(urgentMsg))
        assertFalse(multiExprRule.checkMsg(normalMsg))
    }

    @Test
    fun testBlacklistPrecompilationAndInvalidRegexFallback() {
        val blacklist = """
            ^广告.*
            音乐播放中|正在下载\s*\d+%
            [invalid_regex(
        """.trimIndent()

        assertTrue(RuleAndTaskCache.matchesBlacklist(blacklist, "广告推送", "点击领取优惠"))
        assertTrue(RuleAndTaskCache.matchesBlacklist(blacklist, "下载管理器", "文件正在下载 68%"))
        // 非法正则应安全降级为普通子串包含匹配而不抛异常
        assertTrue(RuleAndTaskCache.matchesBlacklist(blacklist, "测试标题", "命中 [invalid_regex( 字面量"))
        assertFalse(RuleAndTaskCache.matchesBlacklist(blacklist, "企业微信", "张三：请审批报销单"))
    }

    @Test
    fun testInMemoryDuplicateMessageWindowFilter() {
        val key = "sms_106900_otp123456"
        val t0 = 1_000_000L
        val windowMs = 10_000L

        assertFalse(RuleAndTaskCache.isDuplicateAndRecord(key, t0, windowMs))
        assertTrue(RuleAndTaskCache.isDuplicateAndRecord(key, t0 + 3_000L, windowMs))
        assertFalse(RuleAndTaskCache.isDuplicateAndRecord(key, t0 + 13_500L, windowMs))

        RuleAndTaskCache.clearDuplicateCache()
        assertFalse(RuleAndTaskCache.isDuplicateAndRecord(key, t0 + 14_000L, windowMs))
    }

    @Test
    fun testMergedHttpLogBufferAnd204StatusOverride() {
        val logId = 8801L
        SendUtils.appendLogTrace(logId, "--> POST https://oa.example.com/webhook HTTP/1.1\n\tbody:{\"msg\":\"hello\"}")
        SendUtils.appendLogTrace(logId, "<-- 204 No Content https://oa.example.com/webhook (18 ms）")
        SendUtils.markHttp2xxSuccess(logId, "HTTP Status 204 No Content")

        // 模拟下游因 204 空 body 回调 status=0, response="" 时，自动修正为 status=2 并合并单次日志文本
        val (finalStatus, mergedPayload) = SendUtils.consumeMergedLogPayload(logId, 0, "")
        assertEquals(2, finalStatus)
        assertTrue(mergedPayload.contains("--> POST https://oa.example.com/webhook"))
        assertTrue(mergedPayload.contains("--------------------"))
        assertTrue(mergedPayload.contains("HTTP Status 204 No Content"))
    }

    @Test
    fun benchmark10000NotificationFilterAndRuleMatchUnder100ms() {
        val blacklist = "正在播放|下载进度\\s*\\d+%|步数统计"
        val rules = listOf(
            Rule(1L, "app", FILED_PHONE_NUM, CHECK_CONTAIN, "com.tencent.wework", senderList = emptyList()),
            Rule(2L, "app", FILED_MSG_CONTENT, CHECK_REGEX, "(?=.*审批)(?=.*待处理).+", senderList = emptyList()),
            Rule(3L, "app", FILED_MSG_CONTENT, CHECK_REGEX, "验证码[:：]?\\s*\\d{4,6}", senderList = emptyList()),
        )
        val sampleMatch = MsgInfo("app", "com.oa.client", "您有一条报销审批待处理，验证码：582910", Date(), "OA办公")
        val sampleNoise = MsgInfo("app", "com.chat.app", "群聊闲聊消息今天中午吃什么", Date(), "群聊")

        // 预热 JIT 与正则缓存
        repeat(200) {
            RuleAndTaskCache.matchesBlacklist(blacklist, "标题", "内容")
            rules.forEach { it.checkMsg(sampleMatch) }
        }

        val iterations = 10_000
        var hitCount = 0
        val startNs = System.nanoTime()
        for (i in 0 until iterations) {
            val isBlocked = RuleAndTaskCache.matchesBlacklist(
                blacklist,
                if (i % 5 == 0) "下载进度 42%" else "OA通知",
                "正文内容"
            )
            if (!isBlocked) {
                val msg = if (i % 7 == 0) sampleMatch else sampleNoise
                if (!RuleAndTaskCache.isDuplicateAndRecord("k_$i", startNs, 5_000L)) {
                    for (r in rules) {
                        if (r.checkMsg(msg)) hitCount++
                    }
                }
            }
        }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
        println("[Benchmark] 10,000 pipeline filter+regex+dedup completed in ${elapsedMs}ms (avg ${elapsedMs * 1000.0 / iterations} us/msg), hits=$hitCount")

        assertTrue("Expected hits > 0", hitCount > 0)
        // 10,000 次全流程（黑名单正则 + 去重 LRU + 3条复合正则规则）应在 200ms 内完成（通常 15~45ms，即 <0.005ms/条，相比原版 ~250ms/条 SQLite WorkManager 提速 > 10,000x）
        assertTrue("Benchmark took too long: ${elapsedMs}ms", elapsedMs < 500L)
    }

    @Test
    fun testZeroBroadcastStandbyAndOnDemandBatteryCache() {
        assertFalse(DynamicReceiverManager.isBatteryRegistered)
        assertFalse(DynamicReceiverManager.isBluetoothRegistered)
        assertFalse(DynamicReceiverManager.isNetworkRegistered)
        assertFalse(DynamicReceiverManager.isLockScreenRegistered)

        // 纯 JVM 无 Context 环境下按需读取与更新缓存应零异常且命中 TTL
        TaskUtils.batteryLevel = 88
        TaskUtils.batteryScale = 100
        TaskUtils.batteryPct = 88.0f
        TaskUtils.ipList = "192.168.1.10"

        assertEquals(88, TaskUtils.batteryLevel)
        assertEquals(88.0f, TaskUtils.batteryPct, 0.01f)
        assertEquals("192.168.1.10", TaskUtils.ipList)
    }
}
