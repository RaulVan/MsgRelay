package cn.ppps.forwarder.utils

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import cn.ppps.forwarder.receiver.BatteryReceiver
import cn.ppps.forwarder.receiver.BluetoothReceiver
import cn.ppps.forwarder.receiver.LockScreenReceiver
import cn.ppps.forwarder.receiver.NetworkChangeReceiver

/**
 * 系统广播按需动态订阅管理器
 *
 * 设计目标：
 * - 当没有任何启用中的对应类型自动任务时，完全不向 system_server 注册高频系统广播
 *   （ACTION_BATTERY_CHANGED / SCREEN_ON / SCREEN_OFF / USER_PRESENT / CONNECTIVITY_ACTION / 蓝牙广播），
 *   使常驻后台进程在无自动任务场景下保持 0 广播 IPC 唤醒；
 * - 当用户新增、启用、停用或删除自动任务时，由 RuleAndTaskCache 自动同步注册或注销对应 Receiver；
 * - 模板变量（如 {{BATTERY_PCT}}、{{IP_LIST}}）在未订阅广播时由 TaskUtils 通过内核粘性 Intent / 网卡接口按需读取并做短 TTL 缓存。
 */
@Suppress("DEPRECATION")
object DynamicReceiverManager {

    private const val TAG = "DynamicReceiverManager"

    @Volatile
    var isBatteryRegistered: Boolean = false
        private set

    @Volatile
    var isBluetoothRegistered: Boolean = false
        private set

    @Volatile
    var isNetworkRegistered: Boolean = false
        private set

    @Volatile
    var isLockScreenRegistered: Boolean = false
        private set

    private var batteryReceiver: BatteryReceiver? = null
    private var bluetoothReceiver: BluetoothReceiver? = null
    private var networkReceiver: NetworkChangeReceiver? = null
    private var lockScreenReceiver: LockScreenReceiver? = null

    /**
     * 根据当前启用中的自动任务条件集合，动态对齐系统广播订阅状态。
     *
     * @param context Application Context
     * @param activeTriggerTypes 作为主触发条件（task.type）的启用任务类型集合
     * @param referencedConditionTypes 主触发条件 + 次级附加条件（task.conditions）中引用的所有条件类型集合
     */
    @Synchronized
    fun sync(
        context: Context,
        activeTriggerTypes: Set<Int>,
        referencedConditionTypes: Set<Int>,
    ) {
        val appCtx = context.applicationContext ?: context

        // 1. 电量 / 充电状态广播：仅在存在主触发任务时才需实时监听（模板变量与次级条件可直接零唤醒读取内核粘性广播）
        val needBattery = activeTriggerTypes.contains(TASK_CONDITION_BATTERY) ||
            activeTriggerTypes.contains(TASK_CONDITION_CHARGE)
        syncBattery(appCtx, needBattery)

        // 2. 网络变化广播：仅在存在网络状态主触发任务时才需实时监听（次级条件与 IP 标签按需实时查询并带短 TTL 缓存）
        val needNetwork = activeTriggerTypes.contains(TASK_CONDITION_NETWORK)
        syncNetwork(appCtx, needNetwork)

        // 3. 锁屏 / 解锁广播：主触发或次级附加条件引用锁屏动作时订阅
        val needLockScreen = referencedConditionTypes.contains(TASK_CONDITION_LOCK_SCREEN)
        syncLockScreen(appCtx, needLockScreen)

        // 4. 蓝牙状态与扫描广播：主触发或次级附加条件引用蓝牙时订阅
        val needBluetooth = referencedConditionTypes.contains(TASK_CONDITION_BLUETOOTH)
        syncBluetooth(appCtx, needBluetooth)
    }

    private fun syncBattery(context: Context, need: Boolean) {
        if (need && !isBatteryRegistered) {
            runCatching {
                val receiver = BatteryReceiver()
                context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                batteryReceiver = receiver
                isBatteryRegistered = true
                Log.d(TAG, "Registered BatteryReceiver on-demand")
            }.onFailure { Log.w(TAG, "Register BatteryReceiver failed: ${it.message}") }
        } else if (!need && isBatteryRegistered) {
            runCatching {
                batteryReceiver?.let { context.unregisterReceiver(it) }
            }.onFailure { Log.w(TAG, "Unregister BatteryReceiver failed: ${it.message}") }
            batteryReceiver = null
            isBatteryRegistered = false
            Log.d(TAG, "Unregistered BatteryReceiver (0 active battery/charge tasks)")
        }
    }

    private fun syncNetwork(context: Context, need: Boolean) {
        if (need && !isNetworkRegistered) {
            runCatching {
                val receiver = NetworkChangeReceiver()
                val filter = IntentFilter().apply {
                    addAction(ConnectivityManager.CONNECTIVITY_ACTION)
                    addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
                    addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
                }
                context.registerReceiver(receiver, filter)
                networkReceiver = receiver
                isNetworkRegistered = true
                Log.d(TAG, "Registered NetworkChangeReceiver on-demand")
            }.onFailure { Log.w(TAG, "Register NetworkChangeReceiver failed: ${it.message}") }
        } else if (!need && isNetworkRegistered) {
            runCatching {
                networkReceiver?.let { context.unregisterReceiver(it) }
            }.onFailure { Log.w(TAG, "Unregister NetworkChangeReceiver failed: ${it.message}") }
            networkReceiver = null
            isNetworkRegistered = false
            Log.d(TAG, "Unregistered NetworkChangeReceiver (0 active network tasks)")
        }
    }

    private fun syncLockScreen(context: Context, need: Boolean) {
        if (need && !isLockScreenRegistered) {
            runCatching {
                val receiver = LockScreenReceiver()
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_USER_PRESENT)
                }
                context.registerReceiver(receiver, filter)
                lockScreenReceiver = receiver
                isLockScreenRegistered = true
                Log.d(TAG, "Registered LockScreenReceiver on-demand")
            }.onFailure { Log.w(TAG, "Register LockScreenReceiver failed: ${it.message}") }
        } else if (!need && isLockScreenRegistered) {
            runCatching {
                lockScreenReceiver?.let { context.unregisterReceiver(it) }
            }.onFailure { Log.w(TAG, "Unregister LockScreenReceiver failed: ${it.message}") }
            lockScreenReceiver = null
            isLockScreenRegistered = false
            Log.d(TAG, "Unregistered LockScreenReceiver (0 active lock-screen tasks)")
        }
    }

    private fun syncBluetooth(context: Context, need: Boolean) {
        if (need && !isBluetoothRegistered) {
            runCatching {
                val receiver = BluetoothReceiver()
                val filter = IntentFilter().apply {
                    addAction(BluetoothDevice.ACTION_FOUND)
                    addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
                    addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                    addAction(BluetoothAdapter.ACTION_SCAN_MODE_CHANGED)
                    addAction(BluetoothAdapter.ACTION_LOCAL_NAME_CHANGED)
                    addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED)
                    addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                    addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                    addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                }
                context.registerReceiver(receiver, filter)
                bluetoothReceiver = receiver
                isBluetoothRegistered = true
                Log.d(TAG, "Registered BluetoothReceiver on-demand")
            }.onFailure { Log.w(TAG, "Register BluetoothReceiver failed: ${it.message}") }
        } else if (!need && isBluetoothRegistered) {
            runCatching {
                bluetoothReceiver?.let { context.unregisterReceiver(it) }
            }.onFailure { Log.w(TAG, "Unregister BluetoothReceiver failed: ${it.message}") }
            bluetoothReceiver = null
            isBluetoothRegistered = false
            Log.d(TAG, "Unregistered BluetoothReceiver (0 active bluetooth tasks)")
        }
    }
}
