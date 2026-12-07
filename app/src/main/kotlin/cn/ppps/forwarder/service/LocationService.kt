package cn.ppps.forwarder.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.Location
import android.location.LocationManager
import android.os.IBinder
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import cn.ppps.forwarder.App
import cn.ppps.forwarder.entity.LocationInfo
import cn.ppps.forwarder.utils.ACTION_RESTART
import cn.ppps.forwarder.utils.ACTION_START
import cn.ppps.forwarder.utils.ACTION_STOP
import cn.ppps.forwarder.utils.HttpServerUtils
import cn.ppps.forwarder.utils.LocationProviderPicker
import cn.ppps.forwarder.utils.LocationUtils
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.RuleAndTaskCache
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.TASK_CONDITION_LEAVE_ADDRESS
import cn.ppps.forwarder.utils.TASK_CONDITION_TO_ADDRESS
import cn.ppps.forwarder.utils.TaskWorker
import cn.ppps.forwarder.utils.task.TaskUtils
import cn.ppps.forwarder.workers.LocationWorker
import com.king.location.LocationErrorCode
import com.king.location.OnExceptionListener
import com.king.location.OnLocationListener
import com.xuexiang.xaop.util.PermissionUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Date

@SuppressLint("SimpleDateFormat", "MissingPermission")
@Suppress("PrivatePropertyName", "DEPRECATION")
class LocationService : Service() {

    private val TAG: String = LocationService::class.java.simpleName
    private var receiverRegistered = false
    private var geocodeJob: Job? = null

    // 逆地理编码位移缓存：小于 25m 时复用上次地址，避免原地坐标抖动频繁触发网络 Geocoder 与 SP 写入
    @Volatile
    private var lastGeocodedLat: Double = Double.NaN

    @Volatile
    private var lastGeocodedLng: Double = Double.NaN

    @Volatile
    private var lastGeocodedAddress: String = ""

    private val locationStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == LocationManager.PROVIDERS_CHANGED_ACTION) {
                handleLocationStatusChanged()
            }
        }
    }

    companion object {
        private const val GEOCODE_MIN_DISTANCE_METERS = 25f
        private const val PASSIVE_MIN_INTERVAL_MS = 60_000L
        var isRunning = false
    }

    override fun onBind(p0: Intent?): IBinder? = null

    override fun onCreate() {
        Log.i(TAG, "onCreate: ")
        super.onCreate()

        if (!SettingUtils.enableLocation) return

        registerReceiver(locationStatusReceiver, IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION))
        receiverRegistered = true
        startService()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent == null) return START_NOT_STICKY
        Log.i(TAG, "onStartCommand: ${intent.action}")

        when {
            intent.action == ACTION_START && !isRunning -> startService()
            intent.action == ACTION_STOP && isRunning -> stopService()
            intent.action == ACTION_RESTART -> restartLocation()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        Log.i(TAG, "onDestroy: ")
        super.onDestroy()

        geocodeJob?.cancel()
        if (isRunning) {
            stopService()
        }
        if (receiverRegistered) {
            runCatching { unregisterReceiver(locationStatusReceiver) }
            receiverRegistered = false
        }
    }

    private fun hasActiveGeofenceTasks(): Boolean {
        return RuleAndTaskCache.hasActiveTask(TASK_CONDITION_TO_ADDRESS)
                || RuleAndTaskCache.hasActiveTask(TASK_CONDITION_LEAVE_ADDRESS)
    }

    private fun startService() {
        try {
            HttpServerUtils.apiLocationCache = LocationInfo()
            TaskUtils.locationInfoOld = LocationInfo()

            if (SettingUtils.enableLocation && PermissionUtils.isGranted(
                    android.Manifest.permission.ACCESS_COARSE_LOCATION,
                    android.Manifest.permission.ACCESS_FINE_LOCATION
                )
            ) {
                // 先用系统已知缓存位置快速预热，避免被动监听初期无缓存
                seedFromLastKnownLocation()

                App.LocationClient.setOnLocationListener(object : OnLocationListener() {
                    override fun onLocationChanged(location: Location) {
                        handleLocationUpdateAsync(location)
                    }
                })

                App.LocationClient.setOnExceptionListener(object : OnExceptionListener {
                    override fun onException(@LocationErrorCode errorCode: Int, e: Exception) {
                        Log.w(TAG, "onException(errorCode = $errorCode, e = $e)")
                        restartLocation()
                    }
                })

                restartLocation()
                isRunning = true
            } else if (!SettingUtils.enableLocation && App.LocationClient.isStarted()) {
                App.LocationClient.stopLocation()
                isRunning = false
            }
        } catch (e: Exception) {
            Log.e(TAG, "startService: ${e.message}", e)
            isRunning = false
        }
    }

    private fun seedFromLastKnownLocation() {
        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
            val candidates = listOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            )
            val best = candidates.mapNotNull { provider ->
                runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
            }.maxByOrNull { it.time } ?: return

            handleLocationUpdateAsync(best, triggerTasks = false)
        } catch (e: Exception) {
            Log.d(TAG, "seedFromLastKnownLocation ignored: ${e.message}")
        }
    }

    private fun handleLocationUpdateAsync(location: Location, triggerTasks: Boolean = true) {
        val app = (applicationContext as? App) ?: return
        geocodeJob?.cancel()
        geocodeJob = app.applicationScope.launch(Dispatchers.IO) {
            try {
                val lat = location.latitude
                val lng = location.longitude
                val needGeocode = lastGeocodedAddress.isEmpty()
                        || lastGeocodedLat.isNaN()
                        || distanceMeters(lastGeocodedLat, lastGeocodedLng, lat, lng) >= GEOCODE_MIN_DISTANCE_METERS

                val address = if (needGeocode) {
                    val resolved = runCatching {
                        val list = App.Geocoder.getFromLocation(lat, lng, 1)
                        if (!list.isNullOrEmpty()) list[0].getAddressLine(0) ?: "" else ""
                    }.getOrDefault("")
                    if (resolved.isNotEmpty()) {
                        lastGeocodedLat = lat
                        lastGeocodedLng = lng
                        lastGeocodedAddress = resolved
                    }
                    resolved.ifEmpty { lastGeocodedAddress }
                } else {
                    lastGeocodedAddress
                }

                val locationInfoNew = LocationInfo(
                    lng,
                    lat,
                    address,
                    RuleAndTaskCache.formatDate(Date(location.time)),
                    location.provider.toString()
                )

                // 仅当坐标距离变化超过 5 米或地址发生变化时才更新持久化缓存
                val prevCached = TaskUtils.locationInfoNew
                val movedEnough = prevCached.latitude == 0.0 && prevCached.longitude == 0.0
                        || distanceMeters(prevCached.latitude, prevCached.longitude, lat, lng) >= 5f
                        || prevCached.address != address
                if (movedEnough) {
                    HttpServerUtils.apiLocationCache = locationInfoNew
                    TaskUtils.locationInfoNew = locationInfoNew
                }

                if (!triggerTasks) {
                    TaskUtils.locationInfoOld = locationInfoNew
                    return@launch
                }

                val hasToTask = RuleAndTaskCache.hasActiveTask(TASK_CONDITION_TO_ADDRESS)
                val hasLeaveTask = RuleAndTaskCache.hasActiveTask(TASK_CONDITION_LEAVE_ADDRESS)
                if (!hasToTask && !hasLeaveTask) {
                    TaskUtils.locationInfoOld = locationInfoNew
                    return@launch
                }

                val locationInfoOld = TaskUtils.locationInfoOld
                if (locationInfoOld.longitude != locationInfoNew.longitude
                    || locationInfoOld.latitude != locationInfoNew.latitude
                    || locationInfoOld.address != locationInfoNew.address
                ) {
                    val locationJsonOld = RuleAndTaskCache.GSON.toJson(locationInfoOld)
                    val locationJsonNew = RuleAndTaskCache.GSON.toJson(locationInfoNew)
                    if (hasToTask) {
                        enqueueLocationWorkerRequest(TASK_CONDITION_TO_ADDRESS, locationJsonOld, locationJsonNew)
                    }
                    if (hasLeaveTask) {
                        enqueueLocationWorkerRequest(TASK_CONDITION_LEAVE_ADDRESS, locationJsonOld, locationJsonNew)
                    }
                    TaskUtils.locationInfoOld = locationInfoNew
                }
            } catch (e: Exception) {
                Log.w(TAG, "handleLocationUpdateAsync error: ${e.message}")
            }
        }
    }

    private fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Float {
        val results = FloatArray(1)
        Location.distanceBetween(lat1, lng1, lat2, lng2, results)
        return results[0]
    }

    private fun stopService() {
        geocodeJob?.cancel()
        HttpServerUtils.apiLocationCache = LocationInfo()
        TaskUtils.locationInfoOld = LocationInfo()

        isRunning = try {
            if (App.LocationClient.isStarted()) {
                App.LocationClient.stopLocation()
            }
            stopForeground(true)
            stopSelf()
            false
        } catch (e: Exception) {
            Log.e(TAG, "stopService: ${e.message}", e)
            true
        }
    }

    private fun restartLocation() {
        if (App.LocationClient.isStarted()) {
            App.LocationClient.stopLocation()
        }
        if (LocationUtils.isLocationEnabled(App.context) && LocationUtils.hasLocationCapability(App.context)) {
            val activeGeofence = hasActiveGeofenceTasks()
            val minInterval = if (activeGeofence) {
                SettingUtils.locationMinInterval
            } else {
                maxOf(SettingUtils.locationMinInterval, PASSIVE_MIN_INTERVAL_MS)
            }
            val minDistance = if (activeGeofence) {
                SettingUtils.locationMinDistance
            } else {
                maxOf(SettingUtils.locationMinDistance, GEOCODE_MIN_DISTANCE_METERS.toInt())
            }

            val locationOption = App.LocationClient.getLocationOption()
                .setAccuracy(SettingUtils.locationAccuracy)
                .setPowerRequirement(SettingUtils.locationPowerRequirement)
                .setMinTime(minInterval)
                .setMinDistance(minDistance)
                .setOnceLocation(false)
                .setLastKnownLocation(!activeGeofence)
                .apply {
                    // 有地理围栏任务时按用户设定精度选 provider；无围栏任务时降级为 PASSIVE_PROVIDER 被动零射频耗电监听
                    val provider = if (activeGeofence) {
                        LocationProviderPicker.primary(App.context)
                    } else {
                        LocationProviderPicker.passiveOrNetwork(App.context)
                    }
                    provider?.let { setProvider(it) }
                }
            App.LocationClient.setLocationOption(locationOption)
            App.LocationClient.startLocation()
        } else {
            Log.w(TAG, "restartLocation: 定位服务未开启")
        }
    }

    private fun enqueueLocationWorkerRequest(
        conditionType: Int, locationJsonOld: String, locationJsonNew: String
    ) {
        val locationWorkerRequest = OneTimeWorkRequestBuilder<LocationWorker>().setInputData(
            workDataOf(
                TaskWorker.CONDITION_TYPE to conditionType,
                "locationJsonOld" to locationJsonOld,
                "locationJsonNew" to locationJsonNew
            )
        ).build()
        WorkManager.getInstance(applicationContext).enqueue(locationWorkerRequest)
    }

    private fun handleLocationStatusChanged() {
        if (LocationUtils.isLocationEnabled(App.context) && LocationUtils.hasLocationCapability(App.context)) {
            if (SettingUtils.enableLocation && !App.LocationClient.isStarted()) {
                restartLocation()
            }
        } else {
            if (SettingUtils.enableLocation && App.LocationClient.isStarted()) {
                App.LocationClient.stopLocation()
            }
        }
    }
}
