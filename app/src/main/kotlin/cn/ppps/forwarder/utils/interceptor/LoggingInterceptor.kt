package cn.ppps.forwarder.utils.interceptor

import cn.ppps.forwarder.App
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SendUtils
import com.xuexiang.xhttp2.interceptor.HttpLoggingInterceptor

/**
 * 兼容保留类（各 HTTP 通道已迁移至全局单例 ForwardHttpInterceptor 以复用连接池）
 * 若仍有调用，仅向 SendUtils 内存缓冲追加日志，不再逐行创建 UpdateLogsWorker。
 */
@Suppress("PrivatePropertyName")
class LoggingInterceptor(private val logId: Long) : HttpLoggingInterceptor("custom") {

    private val TAG: String = LoggingInterceptor::class.java.simpleName

    init {
        level = if (App.isDebug) Level.BODY else Level.PARAM
    }

    override fun log(message: String) {
        Log.d(TAG, message)
        SendUtils.appendLogTrace(logId, message)
    }
}
