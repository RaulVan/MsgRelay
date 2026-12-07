package cn.ppps.forwarder.utils

import android.app.ActivityManager
import android.content.Context
import cn.ppps.forwarder.service.ForegroundService
import cn.ppps.forwarder.service.HttpServerService
import io.reactivex.Completable
import io.reactivex.Observable
import io.reactivex.ObservableEmitter
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

@Suppress("DEPRECATION", "MemberVisibilityCanBePrivate")
class FrpcUtils private constructor() {

    companion object {

        fun waitService(serviceName: String, context: Context): Completable {
            if (isServiceRunning(serviceName, context)) {
                return Completable.complete()
            }
            return Completable.fromObservable(
                Observable.interval(300, 500, TimeUnit.MILLISECONDS)
                    .take(20)
                    .takeUntil { isServiceRunning(serviceName, context) }
            )
        }

        fun isServiceRunning(serviceName: String, context: Context): Boolean {
            if (serviceName == ForegroundService::class.java.name) return ForegroundService.isRunning
            if (serviceName == HttpServerService::class.java.name) return HttpServerService.isRunning
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val runningServices = am.getRunningServices(128)
            for (runningServiceInfo in runningServices) {
                if (runningServiceInfo.service.className == serviceName) {
                    return true
                }
            }
            return false
        }

        fun getStringFromRaw(context: Context, rawName: Int): Observable<String?> {
            return Observable.create { emitter: ObservableEmitter<String?> ->
                val reader = BufferedReader(InputStreamReader(context.resources.openRawResource(rawName)))
                var line: String?
                val result = StringBuilder()
                while (reader.readLine().also { line = it } != null) {
                    result.append(line).append("\n")
                }
                reader.close()
                emitter.onNext(result.toString())
                emitter.onComplete()
            }
        }

    }
}