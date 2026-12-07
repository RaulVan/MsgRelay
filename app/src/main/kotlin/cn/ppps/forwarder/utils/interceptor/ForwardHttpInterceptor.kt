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
import okhttp3.internal.http.HttpHeaders
import okio.Buffer
import okio.GzipSource
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * 全局共享无状态转发 HTTP 网络层拦截器（通过 XHttp.addNetworkInterceptor 注册）
 *
 * 核心设计：
 * 1. 位于 XHttp2 的 HeadersInterceptor 之后、真实 Socket 发包之前执行：读取并彻底剥离内部请求头
 *    X-SmsF-Internal-Log-Id（绝不发往外部服务器），且能获取真实复用连接与协议（HTTP/1.1 或 h2）；
 * 2. 使用非破坏性 Buffer.clone()（自动兼容 Content-Encoding: gzip 解压预览）在内存中一次性聚合请求/响应追踪日志，
 *    在回调结束时与最终状态合并为 1 次 SQLite UPDATE，消灭原先单次请求 6~30 个 UpdateLogsWorker；
 * 3. 网络 IO 期间通过 try/finally 精确维护短时 WakeLock 引用计数。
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
            ?: return chain.proceed(rawRequest) // 非转发通道请求零开销直通

        val logId = logIdHeader.toLongOrNull() ?: 0L
        val cleanRequest = rawRequest.newBuilder().removeHeader(HEADER_INTERNAL_LOG_ID).build()
        val isDebug = App.isDebug
        val shouldRecordTrace = logId > 0L || isDebug

        FastForwardPipeline.acquireFlight()
        val trace = if (shouldRecordTrace) StringBuilder(256) else null
        try {
            if (trace != null) {
                val protocol = chain.connection()?.protocol() ?: Protocol.HTTP_1_1
                appendRequestTrace(trace, cleanRequest, protocol, isDebug)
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

            if (trace != null) {
                appendResponseTrace(trace, response, tookMs, isDebug)
                val traceText = trace.toString().trimEnd()
                if (isDebug) Log.d(TAG, "HTTP done in ${tookMs}ms, logId=$logId")
                if (logId > 0L && traceText.isNotEmpty()) {
                    SendUtils.appendLogTrace(logId, traceText)
                }
            }

            return response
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

    private fun appendResponseTrace(sb: StringBuilder, response: Response, tookMs: Long, includeHeaders: Boolean) {
        if (includeHeaders) {
            sb.append("------RESPONSE------\nAt ").append(RuleAndTaskCache.formatDate(Date())).append('\n')
        }
        sb.append("<-- ").append(response.code()).append(' ').append(response.message()).append(' ')
            .append(response.request().url()).append(" (").append(tookMs).append(" ms）\n")

        if (includeHeaders) {
            val headers = response.headers()
            for (i in 0 until headers.size()) {
                sb.append('\t').append(headers.name(i)).append(": ").append(headers.value(i)).append('\n')
            }
        }

        val responseBody = response.body()
        if (HttpHeaders.hasBody(response) && responseBody != null) {
            if (HttpUtils.isPlaintext(responseBody.contentType())) {
                val bodyStr = peekResponseBodyString(response)
                sb.append("\tbody:").append(bodyStr).append('\n')
            } else {
                sb.append("\tbody: maybe [file part] , too large too print , ignored!\n")
            }
        }

        if (includeHeaders) {
            sb.append("<-- END HTTP\n")
        }
    }

    private fun peekResponseBodyString(response: Response): String {
        return try {
            val responseBody = response.body() ?: return ""
            val source = responseBody.source()
            source.request(Long.MAX_VALUE)
            var buffer = source.buffer().clone()
            if ("gzip".equals(response.header("Content-Encoding"), ignoreCase = true)) {
                GzipSource(buffer).use { gzipSource ->
                    val decompressed = Buffer()
                    decompressed.writeAll(gzipSource)
                    buffer = decompressed
                }
            }
            val charset = responseBody.contentType()?.charset(StandardCharsets.UTF_8) ?: StandardCharsets.UTF_8
            buffer.readString(charset)
        } catch (e: Exception) {
            "err:${e.message}"
        }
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
