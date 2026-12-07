package cn.ppps.forwarder.workers

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.entity.result.SendResponse
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.RuleAndTaskCache
import cn.ppps.forwarder.utils.Worker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Date

class UpdateLogsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val sendResponseJson = inputData.getString(Worker.UPDATE_LOGS) ?: return@withContext Result.failure()
            val sendResponse = RuleAndTaskCache.GSON.fromJson(sendResponseJson, SendResponse::class.java)
            if (sendResponse == null || sendResponse.logId == 0L) {
                return@withContext Result.failure()
            }
            if (sendResponse.status >= 0) {
                val response = sendResponse.response + "\nAt " + RuleAndTaskCache.formatDate(Date())
                Core.logs.updateStatus(sendResponse.logId, sendResponse.status, response)
            } else {
                Core.logs.updateResponse(sendResponse.logId, sendResponse.response)
            }
            Result.success()
        } catch (e: Exception) {
            Log.e("UpdateLogsWorker", "UpdateLogsWorker error: ${e.message}", e)
            Result.failure()
        }
    }
}
