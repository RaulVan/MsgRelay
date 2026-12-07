package cn.ppps.forwarder.utils.interceptor

import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SendUtils
import okhttp3.Interceptor
import okhttp3.Response

/**
 * 兼容保留类（已合并至全局 ForwardHttpInterceptor）
 * 不再创建延迟 200ms 的 UpdateLogsWorker，直接通过内存标记通知 SendUtils。
 */
@Suppress("PrivatePropertyName")
class NoContentInterceptor(private val logId: Long) : Interceptor {

    private val TAG: String = NoContentInterceptor::class.java.simpleName

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalResponse = chain.proceed(chain.request())
        if (originalResponse.code() in 201..299) {
            val response = "HTTP Status ${originalResponse.code()} ${originalResponse.message()}"
            Log.d(TAG, response)
            SendUtils.markHttp2xxSuccess(logId, response)
        }
        return originalResponse
    }
}
