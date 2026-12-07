package cn.ppps.forwarder.utils.task

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import cn.ppps.forwarder.App
import cn.ppps.forwarder.R
import cn.ppps.forwarder.entity.LocationInfo
import cn.ppps.forwarder.utils.BatteryUtils
import cn.ppps.forwarder.utils.CommonUtils
import cn.ppps.forwarder.utils.DynamicReceiverManager
import cn.ppps.forwarder.utils.SP_DATA_SIM_SLOT
import cn.ppps.forwarder.utils.SP_IPV4
import cn.ppps.forwarder.utils.SP_IPV6
import cn.ppps.forwarder.utils.SP_IP_LIST
import cn.ppps.forwarder.utils.SP_LOCATION_INFO_NEW
import cn.ppps.forwarder.utils.SP_LOCATION_INFO_OLD
import cn.ppps.forwarder.utils.SP_LOCK_SCREEN_ACTION
import cn.ppps.forwarder.utils.SP_NETWORK_STATE
import cn.ppps.forwarder.utils.SP_SIM_STATE
import cn.ppps.forwarder.utils.SP_WIFI_SSID
import cn.ppps.forwarder.utils.SharedPreference
import cn.ppps.forwarder.utils.TASK_ACTION_ALARM
import cn.ppps.forwarder.utils.TASK_ACTION_CLEANER
import cn.ppps.forwarder.utils.TASK_ACTION_FRPC
import cn.ppps.forwarder.utils.TASK_ACTION_HTTPSERVER
import cn.ppps.forwarder.utils.TASK_ACTION_NOTIFICATION
import cn.ppps.forwarder.utils.TASK_ACTION_RESEND
import cn.ppps.forwarder.utils.TASK_ACTION_RULE
import cn.ppps.forwarder.utils.TASK_ACTION_SENDER
import cn.ppps.forwarder.utils.TASK_ACTION_SENDSMS
import cn.ppps.forwarder.utils.TASK_ACTION_SETTINGS
import cn.ppps.forwarder.utils.TASK_ACTION_TASK
import cn.ppps.forwarder.utils.TASK_CONDITION_APP
import cn.ppps.forwarder.utils.TASK_CONDITION_BATTERY
import cn.ppps.forwarder.utils.TASK_CONDITION_BLUETOOTH
import cn.ppps.forwarder.utils.TASK_CONDITION_CALL
import cn.ppps.forwarder.utils.TASK_CONDITION_CHARGE
import cn.ppps.forwarder.utils.TASK_CONDITION_CRON
import cn.ppps.forwarder.utils.TASK_CONDITION_LEAVE_ADDRESS
import cn.ppps.forwarder.utils.TASK_CONDITION_LOCK_SCREEN
import cn.ppps.forwarder.utils.TASK_CONDITION_NETWORK
import cn.ppps.forwarder.utils.TASK_CONDITION_SIM
import cn.ppps.forwarder.utils.TASK_CONDITION_SMS
import cn.ppps.forwarder.utils.TASK_CONDITION_TO_ADDRESS
import java.util.concurrent.ConcurrentHashMap

/**
 * 自动任务工具类 —— 运行时状态内存驻留化
 *
 * 优化说明：
 * 1. 电量/温度/电压属于系统粘性高频广播（启动注册即同步回调最新值），改为纯内存 @Volatile 驻留 + batteryInfo 惰性格式化，
 *    彻底消除原版每次 ACTION_BATTERY_CHANGED 连续 8 次 SharedPreferences 写盘；
 * 2. 蓝牙扫描发现设备列表改为内存 ConcurrentHashMap，消除发现每台设备时全量 Java ObjectOutputStream 序列化写盘；
 * 3. 低频状态增加内存缓存层，仅在值真正变化时写入 SharedPreferences。
 */
class TaskUtils private constructor() {

    companion object {

        //获取任务类型图标
        fun getTypeImageId(type: Int): Int {
            return when (type) {
                TASK_CONDITION_CRON -> R.drawable.auto_task_icon_custom_time
                TASK_CONDITION_TO_ADDRESS -> R.drawable.auto_task_icon_to_address
                TASK_CONDITION_LEAVE_ADDRESS -> R.drawable.auto_task_icon_leave_address
                TASK_CONDITION_NETWORK -> R.drawable.auto_task_icon_network
                TASK_CONDITION_SIM -> R.drawable.auto_task_icon_sim
                TASK_CONDITION_BATTERY -> R.drawable.auto_task_icon_battery
                TASK_CONDITION_CHARGE -> R.drawable.auto_task_icon_charge
                TASK_CONDITION_LOCK_SCREEN -> R.drawable.auto_task_icon_lock_screen
                TASK_CONDITION_SMS -> R.drawable.auto_task_icon_sms
                TASK_CONDITION_CALL -> R.drawable.auto_task_icon_incall
                TASK_CONDITION_APP -> R.drawable.auto_task_icon_start_activity
                TASK_CONDITION_BLUETOOTH -> R.drawable.auto_task_icon_bluetooth
                TASK_ACTION_SENDSMS -> R.drawable.auto_task_icon_sms
                TASK_ACTION_NOTIFICATION -> R.drawable.auto_task_icon_notification
                TASK_ACTION_CLEANER -> R.drawable.auto_task_icon_cleaner
                TASK_ACTION_SETTINGS -> R.drawable.auto_task_icon_settings
                TASK_ACTION_FRPC -> R.drawable.auto_task_icon_frpc
                TASK_ACTION_HTTPSERVER -> R.drawable.auto_task_icon_http_server
                TASK_ACTION_RULE -> R.drawable.auto_task_icon_rule
                TASK_ACTION_SENDER -> R.drawable.auto_task_icon_sender
                TASK_ACTION_ALARM -> R.drawable.auto_task_icon_alarm
                TASK_ACTION_RESEND -> R.drawable.auto_task_icon_resend
                TASK_ACTION_TASK -> R.drawable.auto_task_icon_task
                else -> R.drawable.auto_task_icon_custom_time
            }
        }

        //获取任务类型图标（灰色）
        fun getTypeGreyImageId(type: Int): Int {
            return when (type) {
                TASK_CONDITION_CRON -> R.drawable.auto_task_icon_custom_time_grey
                TASK_CONDITION_TO_ADDRESS -> R.drawable.auto_task_icon_to_address_grey
                TASK_CONDITION_LEAVE_ADDRESS -> R.drawable.auto_task_icon_leave_address_grey
                TASK_CONDITION_NETWORK -> R.drawable.auto_task_icon_network_grey
                TASK_CONDITION_SIM -> R.drawable.auto_task_icon_sim_grey
                TASK_CONDITION_BATTERY -> R.drawable.auto_task_icon_battery_grey
                TASK_CONDITION_CHARGE -> R.drawable.auto_task_icon_charge_grey
                TASK_CONDITION_LOCK_SCREEN -> R.drawable.auto_task_icon_lock_screen_grey
                TASK_CONDITION_SMS -> R.drawable.auto_task_icon_sms_grey
                TASK_CONDITION_CALL -> R.drawable.auto_task_icon_incall_grey
                TASK_CONDITION_APP -> R.drawable.auto_task_icon_start_activity_grey
                TASK_CONDITION_BLUETOOTH -> R.drawable.auto_task_icon_bluetooth_grey
                TASK_ACTION_SENDSMS -> R.drawable.auto_task_icon_sms_grey
                TASK_ACTION_NOTIFICATION -> R.drawable.auto_task_icon_notification_grey
                TASK_ACTION_CLEANER -> R.drawable.auto_task_icon_cleaner_grey
                TASK_ACTION_SETTINGS -> R.drawable.auto_task_icon_settings_grey
                TASK_ACTION_FRPC -> R.drawable.auto_task_icon_frpc_grey
                TASK_ACTION_HTTPSERVER -> R.drawable.auto_task_icon_http_server_grey
                TASK_ACTION_RULE -> R.drawable.auto_task_icon_rule_grey
                TASK_ACTION_SENDER -> R.drawable.auto_task_icon_sender_grey
                TASK_ACTION_ALARM -> R.drawable.auto_task_icon_alarm_grey
                TASK_ACTION_RESEND -> R.drawable.auto_task_icon_resend_grey
                TASK_ACTION_TASK -> R.drawable.auto_task_icon_task_grey
                else -> R.drawable.auto_task_icon_custom_time_grey
            }
        }

        // ==================== 电池实时状态（按需内核粘性读取 + 5s TTL 内存缓存 + 惰性格式化） ====================

        private const val BATTERY_CACHE_TTL_MS = 5_000L
        private const val NETWORK_CACHE_TTL_MS = 10_000L

        @Volatile
        private var lastBatterySyncMs: Long = 0L

        @Volatile
        private var lastNetworkSyncMs: Long = 0L

        @Volatile
        private var lastIpListSyncMs: Long = 0L

        @Volatile
        private var customBatteryInfoOverride: String? = null

        @Volatile
        private var _batteryLevel: Int = 0

        @Volatile
        private var _batteryScale: Int = 100

        @Volatile
        private var _batteryPct: Float = 0.00F

        @Volatile
        private var _batteryStatus: Int = BatteryManager.BATTERY_STATUS_UNKNOWN

        @Volatile
        private var _batteryPlugged: Int = -1

        @Volatile
        private var _batteryVoltage: Int = 0

        @Volatile
        private var _batteryHealth: Int = BatteryManager.BATTERY_HEALTH_UNKNOWN

        @Volatile
        private var _batteryTemperatureRaw: Int = 0

        @Volatile
        private var _batteryTemperature: Int = 0

        fun peekBatteryLevel(): Int = _batteryLevel
        fun peekBatteryPlugged(): Int = _batteryPlugged
        fun peekBatteryStatus(): Int = _batteryStatus
        fun peekBatteryHealth(): Int = _batteryHealth
        fun peekBatteryVoltage(): Int = _batteryVoltage
        fun peekBatteryTemperature(): Int = _batteryTemperature

        fun updateBatteryFromIntent(intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val tempRaw = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
            _batteryLevel = level
            _batteryScale = scale
            _batteryPct = level.toFloat() / scale.toFloat() * 100f
            _batteryPlugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
            _batteryStatus = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            _batteryVoltage = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
            _batteryTemperatureRaw = tempRaw
            _batteryTemperature = tempRaw / 10
            _batteryHealth = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
            lastBatterySyncMs = System.currentTimeMillis()
        }

        /**
         * 当未注册常驻 BatteryReceiver 时，仅在实际读取电池标签或条件时从系统粘性广播拉取快照并缓存 5 秒，
         * 实现全天 0 次电量广播唤醒同时保持数据实时准确。
         */
        private fun ensureBatteryFresh() {
            if (DynamicReceiverManager.isBatteryRegistered) return
            val now = System.currentTimeMillis()
            if (now - lastBatterySyncMs < BATTERY_CACHE_TTL_MS) return
            if (!App.isContextInitialized()) return
            lastBatterySyncMs = now
            runCatching {
                val sticky = App.context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                if (sticky != null) {
                    updateBatteryFromIntent(sticky)
                }
            }
        }

        // 电池信息：仅在模板替换或电量任务触发读取时按需格式化，避免每次广播拼接字符串
        var batteryInfo: String
            get() {
                customBatteryInfoOverride?.let { return it }
                ensureBatteryFresh()
                return BatteryUtils.buildBatteryInfo(
                    level = _batteryLevel,
                    scale = _batteryScale,
                    voltage = _batteryVoltage,
                    temperatureRaw = _batteryTemperatureRaw,
                    status = _batteryStatus,
                    health = _batteryHealth,
                    plugged = _batteryPlugged,
                ).toString()
            }
            set(value) {
                customBatteryInfoOverride = value.takeIf { it.isNotEmpty() }
            }

        var batteryLevel: Int
            get() {
                ensureBatteryFresh()
                return _batteryLevel
            }
            set(value) {
                _batteryLevel = value
                lastBatterySyncMs = System.currentTimeMillis()
            }

        var batteryScale: Int
            get() {
                ensureBatteryFresh()
                return _batteryScale
            }
            set(value) {
                _batteryScale = value
                lastBatterySyncMs = System.currentTimeMillis()
            }

        var batteryPct: Float
            get() {
                ensureBatteryFresh()
                return _batteryPct
            }
            set(value) {
                _batteryPct = value
                lastBatterySyncMs = System.currentTimeMillis()
            }

        var batteryStatus: Int
            get() {
                ensureBatteryFresh()
                return _batteryStatus
            }
            set(value) {
                _batteryStatus = value
                lastBatterySyncMs = System.currentTimeMillis()
            }

        var batteryPlugged: Int
            get() {
                ensureBatteryFresh()
                return _batteryPlugged
            }
            set(value) {
                _batteryPlugged = value
                lastBatterySyncMs = System.currentTimeMillis()
            }

        var batteryVoltage: Int
            get() {
                ensureBatteryFresh()
                return _batteryVoltage
            }
            set(value) {
                _batteryVoltage = value
                lastBatterySyncMs = System.currentTimeMillis()
            }

        var batteryHealth: Int
            get() {
                ensureBatteryFresh()
                return _batteryHealth
            }
            set(value) {
                _batteryHealth = value
                lastBatterySyncMs = System.currentTimeMillis()
            }

        // 原始 0.1℃ 单位温度，供精确格式化使用
        var batteryTemperatureRaw: Int
            get() {
                ensureBatteryFresh()
                return _batteryTemperatureRaw
            }
            set(value) {
                _batteryTemperatureRaw = value
                lastBatterySyncMs = System.currentTimeMillis()
            }

        // 电池温度（℃）
        var batteryTemperature: Int
            get() {
                ensureBatteryFresh()
                return _batteryTemperature
            }
            set(value) {
                _batteryTemperature = value
                lastBatterySyncMs = System.currentTimeMillis()
            }

        // ==================== 网络、SIM、定位与蓝牙状态（内存缓存 + 按需刷新 + 变更写穿） ====================

        private var spNetworkState: Int by SharedPreference(SP_NETWORK_STATE, 0)
        private var spDataSimSlot: Int by SharedPreference(SP_DATA_SIM_SLOT, 0)
        private var spWifiSsid: String by SharedPreference(SP_WIFI_SSID, "")
        private var spIpv4: String by SharedPreference(SP_IPV4, "")
        private var spIpv6: String by SharedPreference(SP_IPV6, "")
        private var spIpList: String by SharedPreference(SP_IP_LIST, "")
        private var spSimState: Int by SharedPreference(SP_SIM_STATE, 0)
        private var spLocationOld: LocationInfo by SharedPreference(SP_LOCATION_INFO_OLD, LocationInfo())
        private var spLocationNew: LocationInfo by SharedPreference(SP_LOCATION_INFO_NEW, LocationInfo())
        private var spLockScreenAction: String by SharedPreference(SP_LOCK_SCREEN_ACTION, "")

        @Suppress("DEPRECATION")
        private fun ensureNetworkStateFresh() {
            if (DynamicReceiverManager.isNetworkRegistered) return
            val now = System.currentTimeMillis()
            if (now - lastNetworkSyncMs < NETWORK_CACHE_TTL_MS) return
            if (!App.isContextInitialized()) return
            lastNetworkSyncMs = now
            runCatching {
                val cm = App.context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
                val info = cm.activeNetworkInfo
                if (info != null && info.isConnected) {
                    when (info.type) {
                        ConnectivityManager.TYPE_MOBILE -> {
                            memNetworkState = 1
                            memWifiSsid = ""
                        }
                        ConnectivityManager.TYPE_WIFI -> {
                            memNetworkState = 2
                            val wm = App.context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                            val ssid = wm?.connectionInfo?.ssid?.replace("\"", "") ?: ""
                            if (ssid.isNotEmpty() && ssid != "<unknown ssid>") {
                                memWifiSsid = ssid
                            }
                        }
                    }
                } else {
                    memNetworkState = 0
                    memWifiSsid = ""
                }
            }
        }

        private fun ensureLocalIpsFresh() {
            if (DynamicReceiverManager.isNetworkRegistered) return
            val now = System.currentTimeMillis()
            if (now - lastIpListSyncMs < NETWORK_CACHE_TTL_MS) return
            if (!App.isContextInitialized()) return
            lastIpListSyncMs = now
            runCatching {
                val ips = CommonUtils.getIPAddresses().filter { ip ->
                    ip != "127.0.0.1" && ip != "::1" && !ip.startsWith("fe80:") && !ip.startsWith("fec0:")
                }
                memIpList = if (ips.isNotEmpty()) ips.joinToString("\n") else ""
            }
        }

        @Volatile
        private var memNetworkState: Int? = null
        var networkState: Int
            get() {
                ensureNetworkStateFresh()
                return memNetworkState ?: spNetworkState.also { memNetworkState = it }
            }
            set(value) {
                lastNetworkSyncMs = System.currentTimeMillis()
                if (memNetworkState != value) {
                    memNetworkState = value
                    if (App.isContextInitialized()) spNetworkState = value
                }
            }

        @Volatile
        private var memDataSimSlot: Int? = null
        var dataSimSlot: Int
            get() = memDataSimSlot ?: spDataSimSlot.also { memDataSimSlot = it }
            set(value) {
                if (memDataSimSlot != value) {
                    memDataSimSlot = value
                    if (App.isContextInitialized()) spDataSimSlot = value
                }
            }

        @Volatile
        private var memWifiSsid: String? = null
        var wifiSsid: String
            get() {
                ensureNetworkStateFresh()
                return memWifiSsid ?: spWifiSsid.also { memWifiSsid = it }
            }
            set(value) {
                lastNetworkSyncMs = System.currentTimeMillis()
                if (memWifiSsid != value) {
                    memWifiSsid = value
                    if (App.isContextInitialized()) spWifiSsid = value
                }
            }

        @Volatile
        private var memIpv4: String? = null
        var ipv4: String
            get() = memIpv4 ?: spIpv4.also { memIpv4 = it }
            set(value) {
                if (memIpv4 != value) {
                    memIpv4 = value
                    if (App.isContextInitialized()) spIpv4 = value
                }
            }

        @Volatile
        private var memIpv6: String? = null
        var ipv6: String
            get() = memIpv6 ?: spIpv6.also { memIpv6 = it }
            set(value) {
                if (memIpv6 != value) {
                    memIpv6 = value
                    if (App.isContextInitialized()) spIpv6 = value
                }
            }

        @Volatile
        private var memIpList: String? = null
        var ipList: String
            get() {
                ensureLocalIpsFresh()
                return memIpList ?: spIpList.also { memIpList = it }
            }
            set(value) {
                lastIpListSyncMs = System.currentTimeMillis()
                if (memIpList != value) {
                    memIpList = value
                    if (App.isContextInitialized()) spIpList = value
                }
            }

        @Volatile
        private var memSimState: Int? = null
        var simState: Int
            get() = memSimState ?: spSimState.also { memSimState = it }
            set(value) {
                if (memSimState != value) {
                    memSimState = value
                    spSimState = value
                }
            }

        @Volatile
        private var memLocationOld: LocationInfo? = null
        var locationInfoOld: LocationInfo
            get() = memLocationOld ?: spLocationOld.also { memLocationOld = it }
            set(value) {
                if (memLocationOld != value) {
                    memLocationOld = value
                    spLocationOld = value
                }
            }

        @Volatile
        private var memLocationNew: LocationInfo? = null
        var locationInfoNew: LocationInfo
            get() = memLocationNew ?: spLocationNew.also { memLocationNew = it }
            set(value) {
                if (memLocationNew != value) {
                    memLocationNew = value
                    spLocationNew = value
                }
            }

        @Volatile
        private var memLockScreenAction: String? = null
        var lockScreenAction: String
            get() = memLockScreenAction ?: spLockScreenAction.also { memLockScreenAction = it }
            set(value) {
                if (memLockScreenAction != value) {
                    memLockScreenAction = value
                    spLockScreenAction = value
                }
            }

        // 蓝牙瞬态设备集合：纯内存 ConcurrentHashMap，彻底杜绝每次扫描全量 Java 序列化写磁盘
        @Volatile
        var discoveredDevices: MutableMap<String, String> = ConcurrentHashMap()

        @Volatile
        var connectedDevices: MutableMap<String, String> = ConcurrentHashMap()

        @Volatile
        var bluetoothState: Int = BluetoothAdapter.STATE_ON
    }
}
