package cn.ppps.forwarder.utils

import androidx.room.InvalidationTracker
import cn.ppps.forwarder.App
import cn.ppps.forwarder.database.AppDatabase
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.database.entity.Sender
import cn.ppps.forwarder.database.entity.Task
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern

/**
 * 规则、通道、自动任务内存热缓存与预编译正则/语法树中心
 *
 * 设计目标：
 * 1. 读多写少（99.99% 读）：广播与通知到达时无锁 O(1) 判断是否存在启用规则/任务，消除无效 WorkManager 入队；
 * 2. 预组装 Rule.senderList 与 Sender 配置对象，消除 ConvertersSenderList 的 N+1 SQL 查询与重复 Gson 反序列化；
 * 3. 纯 JDK BoundedLruCache 缓存编译后的 Pattern/Regex、RuleLine 语法树及带 TTL 的联系人/归属地，兼容 Android 运行时与纯 JVM 单测。
 */
object RuleAndTaskCache {

    private const val TAG = "RuleAndTaskCache"
    private const val CONTACT_CACHE_TTL_MS = 5 * 60 * 1000L

    val GSON: Gson = Gson()

    /**
     * 纯 JDK 线程安全 LRU 缓存（避免 android.util.LruCache 在 JVM 单元测试下返回 null）
     */
    class BoundedLruCache<K, V>(private val maxSize: Int) {
        private val map = object : LinkedHashMap<K, V>(maxSize, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean {
                return size > maxSize
            }
        }

        @Synchronized
        fun get(key: K): V? = map[key]

        @Synchronized
        fun put(key: K, value: V) {
            map[key] = value
        }

        @Synchronized
        fun getOrPut(key: K, loader: () -> V): V {
            val existing = map[key]
            if (existing != null) return existing
            val created = loader()
            map[key] = created
            return created
        }

        @Synchronized
        fun clear() = map.clear()

        @Synchronized
        fun size(): Int = map.size
    }

    private data class TtlEntry<V>(val value: V, val expireAt: Long)

    private data class Snapshot(
        val sendersById: Map<Long, Sender>,
        val activeRulesByType: Map<String, List<Rule>>,
        val activeTasksByType: Map<Int, List<Task>>,
    )

    @Volatile
    private var databaseRef: AppDatabase? = null

    @Volatile
    private var snapshot: Snapshot? = null

    private val dirty = AtomicBoolean(true)
    private val refreshing = AtomicBoolean(false)
    private val observerRegistered = AtomicBoolean(false)

    // 预编译正则与多重匹配语法树缓存
    private val ignoreCasePatternCache = BoundedLruCache<String, Pattern>(256)
    private val regexCache = BoundedLruCache<String, Regex>(256)
    private val tagExtractRegexCache = BoundedLruCache<String, Regex>(64)
    private val ruleTreeCache = BoundedLruCache<String, RuleLine>(64)

    // 发送通道 JSON 配置反序列化缓存：key = "${senderId}_${jsonSetting.hashCode()}"
    private val senderSettingCache = BoundedLruCache<String, Any>(128)

    // 联系人姓名与号码归属地短时缓存（避免连续短信/通话反复查 ContentResolver）
    private val contactCache = BoundedLruCache<String, TtlEntry<String>>(256)
    private val phoneAreaCache = BoundedLruCache<String, TtlEntry<String>>(256)

    // 已安装应用包名 -> 应用名 O(1) 映射
    @Volatile
    private var userAppNameMap: Map<String, String> = emptyMap()

    @Volatile
    private var systemAppNameMap: Map<String, String> = emptyMap()

    // ThreadLocal 日期格式化器，避免每次模板替换新建 SimpleDateFormat
    private val dateFormatThreadLocal = object : ThreadLocal<MutableMap<String, SimpleDateFormat>>() {
        override fun initialValue(): MutableMap<String, SimpleDateFormat> = HashMap(4)
    }

    // 内存级重复消息去重缓存（替代每次全量重写磁盘 *.history.xml）
    private val duplicateMsgCache = BoundedLruCache<String, Long>(1024)

    fun init(app: App) {
        val db = app.database
        databaseRef = db
        if (observerRegistered.compareAndSet(false, true)) {
            db.invalidationTracker.addObserver(object : InvalidationTracker.Observer(arrayOf("Rule", "Sender", "Task")) {
                override fun onInvalidated(tables: Set<String>) {
                    markDirtyAndRefreshAsync(app)
                }
            })
        }
        markDirtyAndRefreshAsync(app)
    }

    fun markDirtyAndRefreshAsync(app: App? = null) {
        dirty.set(true)
        senderSettingCache.clear()
        val targetApp = app ?: (runCatching { App.context as? App }.getOrNull())
        if (targetApp != null && refreshing.compareAndSet(false, true)) {
            targetApp.applicationScope.launch(Dispatchers.IO) {
                try {
                    ensureSnapshot()
                } catch (e: Exception) {
                    Log.w(TAG, "Async cache refresh failed: ${e.message}")
                } finally {
                    refreshing.set(false)
                }
            }
        }
    }

    private fun ensureSnapshot(): Snapshot? {
        val current = snapshot
        if (current != null && !dirty.get()) return current

        val db = databaseRef ?: runCatching { (App.context as? App)?.database }.getOrNull() ?: return current
        return synchronized(this) {
            val again = snapshot
            if (again != null && !dirty.get()) {
                again
            } else {
                val built = loadSnapshotFromDb(db)
                snapshot = built
                dirty.set(false)
                built
            }
        }
    }

    private fun loadSnapshotFromDb(db: AppDatabase): Snapshot {
        // 1. 先一次性加载全部 Sender，使后续加载 Rule 时 ConvertersSenderList 可直接命中或被覆盖，彻底消除 N+1
        val allSenders = db.senderDao().getAllRaw(androidx.sqlite.db.SimpleSQLiteQuery("SELECT * FROM Sender"))
        val sendersMap = HashMap<Long, Sender>(allSenders.size * 2 + 1)
        for (sender in allSenders) {
            sendersMap[sender.id] = sender
        }
        // 先临时发布 sendersMap 供接下来 Rule 反序列化阶段复用
        val prev = snapshot
        snapshot = Snapshot(
            sendersById = sendersMap,
            activeRulesByType = prev?.activeRulesByType ?: emptyMap(),
            activeTasksByType = prev?.activeTasksByType ?: emptyMap()
        )

        // 2. 一次性加载全部启用中的 Rule 并按 type 分组
        val activeRules = db.ruleDao().getAllRaw(
            androidx.sqlite.db.SimpleSQLiteQuery("SELECT * FROM Rule WHERE status = 1 ORDER BY id ASC")
        )
        val rulesByType = HashMap<String, MutableList<Rule>>(4)
        for (rule in activeRules) {
            // 确保 senderList 使用最新的内存 Sender 实例
            if (rule.senderList.isNotEmpty()) {
                rule.senderList = rule.senderList.mapNotNull { sendersMap[it.id] ?: it }
            }
            rulesByType.getOrPut(rule.type) { ArrayList() }.add(rule)
        }

        // 3. 一次性加载全部启用中的 Task 并按 type 分组，同时提取所有主/次条件引用的类型集合
        val activeTasks = db.taskDao().getAllRaw(
            androidx.sqlite.db.SimpleSQLiteQuery("SELECT * FROM Task WHERE status = 1 ORDER BY id ASC")
        )
        val tasksByType = HashMap<Int, MutableList<Task>>(8)
        val referencedConditionTypes = HashSet<Int>(8)
        for (task in activeTasks) {
            tasksByType.getOrPut(task.type) { ArrayList() }.add(task)
            referencedConditionTypes.add(task.type)
            if (task.conditions.isNotEmpty()) {
                runCatching {
                    val settings = GSON.fromJson(task.conditions, Array<cn.ppps.forwarder.entity.TaskSetting>::class.java)
                    settings?.forEach { referencedConditionTypes.add(it.type) }
                }
            }
        }

        // 4. 按需动态同步系统广播订阅（0 自动任务时彻底注销电量/锁屏/网络/蓝牙广播，实现零空闲唤醒）
        runCatching {
            DynamicReceiverManager.sync(App.context, tasksByType.keys, referencedConditionTypes)
        }

        // 5. 若蓝牙任务的有无发生变化，按需启停蓝牙扫描服务
        val hasBluetoothTask = referencedConditionTypes.contains(TASK_CONDITION_BLUETOOTH)
        if (SettingUtils.enableBluetooth && hasBluetoothTask) {
            runCatching {
                val intent = android.content.Intent(App.context, cn.ppps.forwarder.service.BluetoothScanService::class.java).apply {
                    action = ACTION_START
                }
                App.context.startService(intent)
            }
        }

        // 6. 若地理围栏任务的有无发生切换且定位服务正在运行，通知 LocationService 动态切换主动/被动低功耗模式
        val oldGeofence = prev != null && (!prev.activeTasksByType[TASK_CONDITION_TO_ADDRESS].isNullOrEmpty()
                || !prev.activeTasksByType[TASK_CONDITION_LEAVE_ADDRESS].isNullOrEmpty())
        val newGeofence = !tasksByType[TASK_CONDITION_TO_ADDRESS].isNullOrEmpty()
                || !tasksByType[TASK_CONDITION_LEAVE_ADDRESS].isNullOrEmpty()
        if (prev != null && oldGeofence != newGeofence && cn.ppps.forwarder.service.LocationService.isRunning && SettingUtils.enableLocation) {
            runCatching {
                val intent = android.content.Intent(App.context, cn.ppps.forwarder.service.LocationService::class.java).apply {
                    action = ACTION_RESTART
                }
                App.context.startService(intent)
            }
        }

        return Snapshot(
            sendersById = sendersMap,
            activeRulesByType = rulesByType,
            activeTasksByType = tasksByType,
        )
    }

    /**
     * 供 ConvertersSenderList O(1) 组装通道列表，消除 Room 反序列化 Rule 时的 N+1 SQL 查询
     */
    fun getSendersByIdsFromMemory(rawIds: String): List<Sender>? {
        val current = snapshot ?: return null
        if (rawIds.isBlank()) return emptyList()
        val sendersMap = current.sendersById
        if (sendersMap.isEmpty()) return null

        val result = ArrayList<Sender>(4)
        for (token in rawIds.split(",")) {
            val id = token.trim().toLongOrNull() ?: continue
            val sender = sendersMap[id] ?: return null
            result.add(sender)
        }
        return result
    }

    fun hasActiveRules(type: String): Boolean {
        val snap = ensureSnapshot() ?: return true
        return !snap.activeRulesByType[type].isNullOrEmpty()
    }

    fun getActiveRules(type: String, simSlot: String): List<Rule> {
        val snap = ensureSnapshot() ?: return emptyList()
        val list = snap.activeRulesByType[type] ?: return emptyList()
        if (list.isEmpty()) return emptyList()
        return list.filter { it.simSlot == CHECK_SIM_SLOT_ALL || it.simSlot == simSlot }
    }

    fun hasActiveTask(conditionType: Int): Boolean {
        val snap = ensureSnapshot() ?: return true
        return !snap.activeTasksByType[conditionType].isNullOrEmpty()
    }

    fun getActiveTasks(conditionType: Int): List<Task> {
        val snap = ensureSnapshot() ?: return emptyList()
        return snap.activeTasksByType[conditionType] ?: emptyList()
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> getParsedSenderSetting(sender: Sender, clazz: Class<T>): T {
        val cacheKey = "${sender.id}_${clazz.name}_${sender.jsonSetting.hashCode()}"
        return senderSettingCache.getOrPut(cacheKey) {
            GSON.fromJson(sender.jsonSetting, clazz)
        } as T
    }

    // ==================== 正则、规则树与格式化复用 ====================

    fun getIgnoreCasePattern(pattern: String): Pattern {
        return ignoreCasePatternCache.getOrPut(pattern) {
            Pattern.compile(pattern, Pattern.CASE_INSENSITIVE)
        }
    }

    fun getRegex(pattern: String): Regex {
        return regexCache.getOrPut(pattern) {
            Regex(pattern)
        }
    }

    fun getTagExtractRegex(tagName: String): Regex {
        return tagExtractRegexCache.getOrPut(tagName) {
            Regex("\\{\\{${Regex.escape(tagName)}###(.+?)===(.*?)\\}\\}", RegexOption.IGNORE_CASE)
        }
    }

    fun getOrParseRuleTree(ruleLines: String): RuleLine? {
        if (ruleLines.isBlank()) return null
        return ruleTreeCache.getOrPut(ruleLines) {
            RuleLineUtils.parseRuleTree(ruleLines)
        }
    }

    fun formatDate(date: Date, pattern: String = "yyyy-MM-dd HH:mm:ss"): String {
        val map = dateFormatThreadLocal.get()!!
        val sdf = map.getOrPut(pattern) { SimpleDateFormat(pattern, Locale.getDefault()) }
        return sdf.format(date)
    }

    // ==================== 去重、应用名与联系人缓存 ====================

    /**
     * 检查并记录重复消息：在窗口期内重复返回 true（应拦截），否则记录最新时间戳并返回 false
     */
    @Synchronized
    fun isDuplicateAndRecord(key: String, nowMs: Long, windowMs: Long): Boolean {
        if (windowMs <= 0L) return false
        val prev = duplicateMsgCache.get(key)
        duplicateMsgCache.put(key, nowMs)
        return prev != null && (nowMs - prev) in 0..windowMs
    }

    fun clearDuplicateCache() {
        duplicateMsgCache.clear()
        contactCache.clear()
        phoneAreaCache.clear()
    }

    fun rebuildAppNameMap(userApps: List<AppInfo>, systemApps: List<AppInfo>) {
        val uMap = HashMap<String, String>(userApps.size * 2 + 1)
        for (app in userApps) {
            uMap[app.packageName] = app.name
        }
        val sMap = HashMap<String, String>(systemApps.size * 2 + 1)
        for (app in systemApps) {
            sMap[app.packageName] = app.name
        }
        userAppNameMap = uMap
        systemAppNameMap = sMap
    }

    fun lookupAppName(packageName: String, includeUser: Boolean, includeSystem: Boolean): String {
        if (includeUser) {
            userAppNameMap[packageName]?.let { if (it.isNotEmpty()) return it }
            if (userAppNameMap.isEmpty() && App.UserAppList.isNotEmpty()) {
                App.UserAppList.firstOrNull { it.packageName == packageName }?.let { return it.name }
            }
        }
        if (includeSystem) {
            systemAppNameMap[packageName]?.let { if (it.isNotEmpty()) return it }
            if (systemAppNameMap.isEmpty() && App.SystemAppList.isNotEmpty()) {
                App.SystemAppList.firstOrNull { it.packageName == packageName }?.let { return it.name }
            }
        }
        return ""
    }

    fun getCachedContactName(phoneNumber: String, loader: () -> String): String {
        val now = System.currentTimeMillis()
        val cached = contactCache.get(phoneNumber)
        if (cached != null && now < cached.expireAt) return cached.value
        val loaded = loader()
        contactCache.put(phoneNumber, TtlEntry(loaded, now + CONTACT_CACHE_TTL_MS))
        return loaded
    }

    fun getCachedPhoneArea(phoneNumber: String, loader: () -> String): String {
        val now = System.currentTimeMillis()
        val cached = phoneAreaCache.get(phoneNumber)
        if (cached != null && now < cached.expireAt) return cached.value
        val loaded = loader()
        phoneAreaCache.put(phoneNumber, TtlEntry(loaded, now + CONTACT_CACHE_TTL_MS))
        return loaded
    }

    // 预编译黑名单缓存
    @Volatile
    private var cachedBlacklistRaw: String = ""

    @Volatile
    private var cachedBlacklistMatchers: List<(String) -> Boolean> = emptyList()

    fun matchesBlacklist(rawBlacklist: String, title: String, text: String): Boolean {
        if (rawBlacklist.isEmpty()) return false
        var matchers = cachedBlacklistMatchers
        if (rawBlacklist != cachedBlacklistRaw) {
            matchers = compileBlacklist(rawBlacklist)
            cachedBlacklistMatchers = matchers
            cachedBlacklistRaw = rawBlacklist
        }
        for (matcher in matchers) {
            if (matcher(title) || matcher(text)) return true
        }
        return false
    }

    private fun compileBlacklist(rawBlacklist: String): List<(String) -> Boolean> {
        val list = ArrayList<(String) -> Boolean>()
        for (line in rawBlacklist.split("\n")) {
            val keyword = line.trim()
            if (keyword.isEmpty()) continue
            val matcher: (String) -> Boolean = try {
                val regex = Regex(keyword)
                ({ input -> regex.containsMatchIn(input) })
            } catch (_: Exception) {
                ({ input -> input.contains(keyword) })
            }
            list.add(matcher)
        }
        return list
    }
}
