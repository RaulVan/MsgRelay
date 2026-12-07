package cn.ppps.forwarder.utils.task

import android.bluetooth.BluetoothAdapter
import android.os.BatteryManager
import cn.ppps.forwarder.R
import cn.ppps.forwarder.entity.LocationInfo
import cn.ppps.forwarder.utils.BatteryUtils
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

        // ==================== 电池实时状态（纯内存 + 惰性字符串格式化） ====================

        @Volatile
        private var customBatteryInfoOverride: String? = null

        // 电池信息：仅在模板替换或电量任务触发读取时按需格式化，避免每次广播拼接字符串
        var batteryInfo: String
            get() = customBatteryInfoOverride ?: BatteryUtils.buildBatteryInfo(
                level = batteryLevel,
                scale = batteryScale,
                voltage = batteryVoltage,
                temperatureRaw = batteryTemperatureRaw,
                status = batteryStatus,
                health = batteryHealth,
                plugged = batteryPlugged,
            ).toString()
            set(value) {
                customBatteryInfoOverride = value.takeIf { it.isNotEmpty() }
            }

        @Volatile
        var batteryLevel: Int = 0

        @Volatile
        var batteryScale: Int = 100

        @Volatile
        var batteryPct: Float = 0.00F

        @Volatile
        var batteryStatus: Int = BatteryManager.BATTERY_STATUS_UNKNOWN

        @Volatile
        var batteryPlugged: Int = -1

        @Volatile
        var batteryVoltage: Int = 0

        @Volatile
        var batteryHealth: Int = BatteryManager.BATTERY_HEALTH_UNKNOWN

        // 原始 0.1℃ 单位温度，供精确格式化使用
        @Volatile
        var batteryTemperatureRaw: Int = 0

        // 电池温度（℃）
        @Volatile
        var batteryTemperature: Int = 0

        // ==================== 网络、SIM、定位与蓝牙状态（内存缓存 + 变更写穿） ====================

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

        @Volatile
        private var memNetworkState: Int? = null
        var networkState: Int
            get() = memNetworkState ?: spNetworkState.also { memNetworkState = it }
            set(value) {
                if (memNetworkState != value) {
                    memNetworkState = value
                    spNetworkState = value
                }
            }

        @Volatile
        private var memDataSimSlot: Int? = null
        var dataSimSlot: Int
            get() = memDataSimSlot ?: spDataSimSlot.also { memDataSimSlot = it }
            set(value) {
                if (memDataSimSlot != value) {
                    memDataSimSlot = value
                    spDataSimSlot = value
                }
            }

        @Volatile
        private var memWifiSsid: String? = null
        var wifiSsid: String
            get() = memWifiSsid ?: spWifiSsid.also { memWifiSsid = it }
            set(value) {
                if (memWifiSsid != value) {
                    memWifiSsid = value
                    spWifiSsid = value
                }
            }

        @Volatile
        private var memIpv4: String? = null
        var ipv4: String
            get() = memIpv4 ?: spIpv4.also { memIpv4 = it }
            set(value) {
                if (memIpv4 != value) {
                    memIpv4 = value
                    spIpv4 = value
                }
            }

        @Volatile
        private var memIpv6: String? = null
        var ipv6: String
            get() = memIpv6 ?: spIpv6.also { memIpv6 = it }
            set(value) {
                if (memIpv6 != value) {
                    memIpv6 = value
                    spIpv6 = value
                }
            }

        @Volatile
        private var memIpList: String? = null
        var ipList: String
            get() = memIpList ?: spIpList.also { memIpList = it }
            set(value) {
                if (memIpList != value) {
                    memIpList = value
                    spIpList = value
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
