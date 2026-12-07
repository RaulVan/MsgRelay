package cn.ppps.forwarder.utils

import android.content.Context
import android.os.Build
import cn.ppps.forwarder.App
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import android.util.Log as AndroidLog

@Suppress("unused", "MemberVisibilityCanBePrivate")
object Log {
    const val ASSERT = 7
    const val DEBUG = 3
    const val ERROR = 6
    const val INFO = 4
    const val VERBOSE = 2
    const val WARN = 5

    private const val TAG = "Logger"
    private const val MAX_QUEUE_SIZE = 1024
    private const val IDLE_CLOSE_SECONDS = 5L

    private var logFile: File? = null
    private lateinit var appContext: Context
    private var initDate: String = ""

    // 有界非阻塞队列 + 按需单守护线程批量刷盘，避免"每条日志新建裸线程与频繁开关文件"
    private val logQueue = LinkedBlockingQueue<String>(MAX_QUEUE_SIZE)
    private val workerRunning = AtomicBoolean(false)

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun ensureLogFile(dateFormatter: SimpleDateFormat): File? {
        if (!::appContext.isInitialized) return null
        val currentDate = dateFormatter.format(Date())
        if (currentDate != initDate || logFile == null || !logFile!!.exists()) {
            initDate = currentDate
            val logDir = File(appContext.cacheDir, "logs")
            if (!logDir.exists()) logDir.mkdirs()
            logFile = File(logDir, "log_$currentDate.txt")
        }
        return logFile
    }

    fun logToFile(level: String, tag: String, message: String) {
        if (!App.isDebug || Build.DEVICE == null || !::appContext.isInitialized) return

        val now = System.currentTimeMillis()
        // 非阻塞入队，队列满时丢弃新日志，绝不阻塞业务线程
        if (!logQueue.offer("$now|$level|$tag|$message")) return

        if (workerRunning.compareAndSet(false, true)) {
            Thread({
                drainLogQueue()
            }, "SmsF-LogWriter").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
                start()
            }
        }
    }

    private fun drainLogQueue() {
        val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())
        var writer: BufferedWriter? = null
        var openedFile: File? = null

        try {
            while (true) {
                val entry = logQueue.poll(IDLE_CLOSE_SECONDS, TimeUnit.SECONDS)
                if (entry == null) {
                    // 空闲超时：刷盘并释放文件句柄与线程，实现待机零常驻开销
                    writer?.flush()
                    writer?.close()
                    writer = null
                    openedFile = null
                    workerRunning.set(false)
                    // 双重检查：防止刚置为 false 时又有新日志入队漏消费
                    if (logQueue.isNotEmpty() && workerRunning.compareAndSet(false, true)) {
                        continue
                    }
                    break
                }

                val targetFile = ensureLogFile(dayFormat) ?: continue
                if (writer == null || openedFile != targetFile) {
                    writer?.flush()
                    writer?.close()
                    writer = BufferedWriter(FileWriter(targetFile, true), 8192)
                    openedFile = targetFile
                }

                writeFormattedEntry(writer, timeFormat, entry)
                // 批量排空当前已积压的所有日志后再统一 flush 一次
                var batchCount = 1
                while (batchCount < 128) {
                    val next = logQueue.poll() ?: break
                    writeFormattedEntry(writer, timeFormat, next)
                    batchCount++
                }
                writer.flush()
            }
        } catch (e: Exception) {
            AndroidLog.e(TAG, "Error writing to file: ${e.message}")
        } finally {
            try {
                writer?.flush()
                writer?.close()
            } catch (_: Exception) {
            }
            workerRunning.set(false)
        }
    }

    private fun writeFormattedEntry(writer: BufferedWriter, timeFormat: SimpleDateFormat, raw: String) {
        val sep1 = raw.indexOf('|')
        val sep2 = if (sep1 > 0) raw.indexOf('|', sep1 + 1) else -1
        val sep3 = if (sep2 > 0) raw.indexOf('|', sep2 + 1) else -1
        if (sep3 > 0) {
            val ts = raw.substring(0, sep1).toLongOrNull() ?: System.currentTimeMillis()
            val level = raw.substring(sep1 + 1, sep2)
            val tag = raw.substring(sep2 + 1, sep3)
            val msg = raw.substring(sep3 + 1)
            writer.append(timeFormat.format(Date(ts)))
                .append(" | ").append(level)
                .append(" | ").append(tag)
                .append(" | ").append(msg)
                .append("\n\n")
        } else {
            writer.append(raw).append("\n\n")
        }
    }

    fun v(tag: String, message: String) {
        if (!App.isDebug) return
        if (Build.DEVICE != null) AndroidLog.v(tag, message)
        logToFile("V", tag, message)
    }

    fun v(tag: String, message: String, throwable: Throwable) {
        if (!App.isDebug) return
        val logMessage = "${message}\n${getStackTraceString(throwable)}"
        if (Build.DEVICE != null) AndroidLog.v(tag, logMessage)
        logToFile("V", tag, logMessage)
    }

    fun d(tag: String, message: String) {
        if (!App.isDebug) return
        if (Build.DEVICE != null) AndroidLog.d(tag, message)
        logToFile("D", tag, message)
    }

    fun d(tag: String, message: String, throwable: Throwable) {
        if (!App.isDebug) return
        val logMessage = "${message}\n${getStackTraceString(throwable)}"
        if (Build.DEVICE != null) AndroidLog.d(tag, logMessage)
        logToFile("D", tag, logMessage)
    }

    fun i(tag: String, message: String) {
        if (!App.isDebug) return
        if (Build.DEVICE != null) AndroidLog.i(tag, message)
        logToFile("I", tag, message)
    }

    fun i(tag: String, message: String, throwable: Throwable) {
        if (!App.isDebug) return
        val logMessage = "${message}\n${getStackTraceString(throwable)}"
        if (Build.DEVICE != null) AndroidLog.i(tag, logMessage)
        logToFile("I", tag, logMessage)
    }

    fun w(tag: String, message: String) {
        if (Build.DEVICE != null) AndroidLog.w(tag, message)
        logToFile("W", tag, message)
    }

    fun w(tag: String, throwable: Throwable) {
        val logMessage = getStackTraceString(throwable)
        if (Build.DEVICE != null) AndroidLog.w(tag, logMessage)
        logToFile("W", tag, logMessage)
    }

    fun w(tag: String, message: String, throwable: Throwable) {
        val logMessage = "${message}\n${getStackTraceString(throwable)}"
        if (Build.DEVICE != null) AndroidLog.w(tag, logMessage)
        logToFile("W", tag, logMessage)
    }

    fun e(tag: String, message: String) {
        if (Build.DEVICE != null) AndroidLog.e(tag, message)
        logToFile("E", tag, message)
    }

    fun e(tag: String, message: String, throwable: Throwable) {
        val logMessage = "${message}\n${getStackTraceString(throwable)}"
        if (Build.DEVICE != null) AndroidLog.e(tag, logMessage)
        logToFile("E", tag, logMessage)
    }

    fun wtf(tag: String, message: String) {
        if (Build.DEVICE != null) AndroidLog.wtf(tag, message)
        logToFile("WTF", tag, message)
    }

    fun wtf(tag: String, throwable: Throwable) {
        val logMessage = getStackTraceString(throwable)
        if (Build.DEVICE != null) AndroidLog.wtf(tag, logMessage)
        logToFile("WTF", tag, logMessage)
    }

    fun wtf(tag: String, message: String, throwable: Throwable) {
        val logMessage = "${message}\n${getStackTraceString(throwable)}"
        if (Build.DEVICE != null) AndroidLog.wtf(tag, logMessage)
        logToFile("WTF", tag, logMessage)
    }

    fun getStackTraceString(throwable: Throwable): String {
        return if (Build.DEVICE != null) AndroidLog.getStackTraceString(throwable) else throwable.stackTraceToString()
    }

    fun isLoggable(tag: String?, level: Int): Boolean {
        return Build.DEVICE != null && AndroidLog.isLoggable(tag, level)
    }

    fun println(priority: Int, tag: String, message: String) {
        if (Build.DEVICE != null) AndroidLog.println(priority, tag, message)
        logToFile("P", tag, message)
    }
}
