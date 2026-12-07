package cn.ppps.forwarder.workers

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.utils.FastForwardPipeline
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.RuleAndTaskCache
import cn.ppps.forwarder.utils.Worker

/**
 * 保留作为 WorkManager 兼容入口，核心转发统一委托给 FastForwardPipeline 内存流水线
 */
class SendWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val TAG: String = SendWorker::class.java.simpleName

    override suspend fun doWork(): Result {
        return try {
            val msgInfoJson = inputData.getString(Worker.SEND_MSG_INFO)
            if (msgInfoJson.isNullOrBlank()) {
                return Result.failure(workDataOf("send" to "msgInfoJson is null"))
            }
            val msgInfo = RuleAndTaskCache.GSON.fromJson(msgInfoJson, MsgInfo::class.java)
                ?: return Result.failure(workDataOf("send" to "msgInfo parse null"))

            FastForwardPipeline.process(msgInfo)
            Result.success()
        } catch (e: Exception) {
            Log.e(TAG, "SendWorker error: ${e.message}", e)
            Result.failure(workDataOf("send" to e.message.toString()))
        }
    }
}
