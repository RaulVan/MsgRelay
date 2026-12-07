package cn.ppps.forwarder.utils.interceptor

import cn.ppps.forwarder.App
import cn.ppps.forwarder.utils.FastForwardPipeline
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.RuleAndTaskCache
import cn.ppps.forwarder.utils.SendUtils
import com.xuexiang.xhttp2.utils.HttpUtils
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.internal.http.HttpHeaders
import okio.Buffer
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * 全局共享无状态转发 HTTP 拦截器
 *
 * 核心优化：
 * 1. 全局仅注册 1 个实例，通过内部请求头 X-SmsF-Internal-Log-Id 传递 logId 并在发往网络前自动剥离，
 *    避免原先每次请求调用 request.addInterceptor(LoggingInterceptor(logId)) 导致 XHttp2 每次重建 OkHttpClient，
 *    从而 100% 复用全局 TCP Keep-Alive / HTTP2 连接池与 TLS 会话；
 * 2. 在内存中一次性聚合请求/响应日志，请求结束后随最终状态合并为 1 次 SQLite UPDATE（替代原先单请求 6~30 个 UpdateLogsWorker）；
 * 3. 网络 IO 期间自动通过 try/finally 精确维护短时 WakeLock 引用计数。
 */
class ForwardHttpInterceptor : Interceptor {

    companion object {
        const val HEADER_INTERNAL_LOG_ID = "X-SmsF-Internal-Log-Id"
        private const val TAG = "ForwardHttpInterceptor"
    }

    @Throws(IOException::class)
    override fun intercept(chain: Interceptor.Chain): Response {
        val rawRequest = chain.request()
        val logIdHeader = rawRequest.header(HEADER_INTERNAL_LOG_ID)
        if (logIdHeader == null) {
            // 非转发通道请求（如检查更新等），零额外开销直通
            return chain.proceed(rawRequest)
        }

        val logId = logIdHeader.toLongOrNull() ?: 0L
        val cleanRequest = rawRequest.newBuilder().removeHeader(HEADER_INTERNAL_LOG_ID).build()
        val isDebug = App.isDebug
        val shouldRecordTrace = logId > 0L || isDebug

        FastForwardPipeline.acquireFlight()
        val trace = if (shouldRecordTrace) StringBuilder(256) else null
        try {
            if (trace != null) {
                appendRequestTrace(trace, cleanRequest, chain.connection()?.protocol() ?: Protocol.HTTP_1_1, isDebug)
            }

            val startNs = System.nanoTime()
            val response = try {
                chain.proceed(cleanRequest)
            } catch (e: Exception) {
                if (logId > 0L && trace != null && trace.isNotEmpty()) {
                    SendUtils.appendLogTrace(logId, trace.toString().trimEnd())
                }
                throw e
            }
            val tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

            // 兼容 HTTP 201..299（含 204 No Content）成功判定，无需延迟 200ms 启动 UpdateLogsWorker
            if (response.code() in 201..299 && logId > 0L) {
                SendUtils.markHttp2xxSuccess(logId, "HTTP Status ${response.code()} ${response.message()}")
            }

            val finalResponse = if (trace != null) {
                appendResponseTrace(trace, response, tookMs, isDebug)
            } else {
                response
            }

            if (trace != null && trace.isNotEmpty()) {
                val traceText = trace.toString().trimEnd()
                if (isDebug) Log.d(TAG, traceText)
                if (logId > 0L) {
                    SendUtils.appendLogTrace(logId, traceText)
                }
            }

            return finalResponse
        } finally {
            FastForwardPipeline.releaseFlight()
        }
    }

    private fun appendRequestTrace(sb: StringBuilder, request: Request, protocol: Protocol, includeHeaders: Boolean) {
        if (includeHeaders) {
            sb.append("------REQUEST------\nAt ").append(RuleAndTaskCache.formatDate(Date())).append('\n')
        }
        sb.append("--> ").append(request.method()).append(' ').append(request.url()).append(' ').append(protocol).append('\n')

        if (includeHeaders) {
            val headers = request.headers()
            for (i in 0 until headers.size()) {
                sb.append('\t').append(headers.name(i)).append(": ").append(headers.value(i)).append('\n')
            }
        }

        val requestBody = request.body()
        if (requestBody != null) {
            if (HttpUtils.isPlaintext(requestBody.contentType())) {
                sb.append("\tbody:").append(requestBodyToString(request)).append('\n')
            } else {
                sb.append("\tbody: maybe [file part] , too large too print , ignored!\n")
            }
        }
        if (includeHeaders) {
            sb.append("--> END ").append(request.method()).append('\n')
        }
    }

    private fun appendResponseTrace(sb: StringBuilder, response: Response, tookMs: Long, includeHeaders: Boolean): Response {
        if (includeHeaders) {
            sb.append("------RESPONSE------\nAt ").append(RuleAndTaskCache.formatDate(Date())).append('\n')
        }
        val clone = response.newBuilder().build()
        var responseBody = clone.body()
        sb.append("<-- ").append(clone.code()).append(' ').append(clone.message()).append(' ')
            .append(clone.request().url()).append(" (").append(tookMs).append(" ms）\n")

        if (includeHeaders) {
            val headers = clone.headers()
            for (i in 0 until headers.size()) {
                sb.append('\t').append(headers.name(i)).append(": ").append(headers.value(i)).append('\n')
            }
        }

        if (HttpHeaders.hasBody(clone) && responseBody != null) {
            if (HttpUtils.isPlaintext(responseBody.contentType())) {
                val bodyStr = responseBody.string()
                sb.append("\tbody:").append(bodyStr).append('\n')
                responseBody = ResponseBody.create(responseBody.contentType(), bodyStr)
                if (includeHeaders) sb.append("<-- END HTTP\n")
                return response.newBuilder().body(responseBody).build()
            } else {
                sb.append("\tbody: maybe [file part] , too large too print , ignored!\n")
            }
        }

        if (includeHeaders) {
            sb.append("<-- END HTTP\n")
        }
        return response
    }

    private fun requestBodyToString(request: Request): String {
        return try {
            val copy = request.newBuilder().build()
            val body = copy.body() ?: return ""
            val buffer = Buffer()
            body.writeTo(buffer)
            val charset = body.contentType()?.charset(StandardCharsets.UTF_8) ?: StandardCharsets.UTF_8
            buffer.readString(charset)
        } catch (e: Exception) {
            "err:${e.message}"
        }
    }
}
