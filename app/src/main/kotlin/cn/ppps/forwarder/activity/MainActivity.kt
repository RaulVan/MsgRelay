package cn.ppps.forwarder.activity

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.ImageViewCompat
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import cn.ppps.forwarder.App
import cn.ppps.forwarder.R
import cn.ppps.forwarder.core.BaseActivity
import cn.ppps.forwarder.databinding.ActivityMainBinding
import cn.ppps.forwarder.fragment.AppListFragment
import cn.ppps.forwarder.fragment.FrpcFragment
import cn.ppps.forwarder.fragment.LogsFragment
import cn.ppps.forwarder.fragment.RulesFragment
import cn.ppps.forwarder.fragment.SendersFragment
import cn.ppps.forwarder.fragment.SettingsFragment
import cn.ppps.forwarder.fragment.TasksFragment
import cn.ppps.forwarder.service.ForegroundService
import cn.ppps.forwarder.utils.ACTION_START
import cn.ppps.forwarder.utils.CommonUtils.Companion.restartApplication
import cn.ppps.forwarder.utils.CommonUtils.Companion.showPrivacyDialog
import cn.ppps.forwarder.utils.EVENT_LOAD_APP_LIST
import cn.ppps.forwarder.utils.FRPC_LIB_DOWNLOAD_URL
import cn.ppps.forwarder.utils.FRPC_LIB_VERSION
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.XToastUtils
import cn.ppps.forwarder.utils.sdkinit.XUpdateInit
import cn.ppps.forwarder.widget.GuideTipsDialog.Companion.showTips
import cn.ppps.forwarder.workers.LoadAppListWorker
import com.hjq.permissions.OnPermissionCallback
import com.hjq.permissions.XXPermissions
import com.hjq.permissions.permission.PermissionLists
import com.hjq.permissions.permission.base.IPermission
import com.jeremyliao.liveeventbus.LiveEventBus
import com.xuexiang.xhttp2.XHttp
import com.xuexiang.xpage.base.XPageFragment
import com.xuexiang.xpage.core.CoreSwitchBean
import com.xuexiang.xpage.enums.CoreAnim
import com.xuexiang.xhttp2.callback.DownloadProgressCallBack
import com.xuexiang.xhttp2.exception.ApiException
import com.xuexiang.xui.XUI.getContext
import com.xuexiang.xui.utils.WidgetUtils
import com.xuexiang.xui.widget.dialog.materialdialog.DialogAction
import com.xuexiang.xui.widget.dialog.materialdialog.GravityEnum
import com.xuexiang.xui.widget.dialog.materialdialog.MaterialDialog
import com.xuexiang.xutil.app.ActivityUtils
import com.xuexiang.xutil.file.FileUtils
import com.xuexiang.xutil.net.NetworkUtils
import java.io.File

@Suppress("PrivatePropertyName", "unused", "DEPRECATION")
class MainActivity : BaseActivity<ActivityMainBinding?>() {

    private val TAG: String = MainActivity::class.java.simpleName
    private var needToAppListFragment = false
    private var currentTabIndex = -1

    private data class NavTab(
        val container: View,
        val pill: View,
        val icon: ImageView,
        val label: TextView,
        val pageClass: Class<out XPageFragment>,
    )

    private lateinit var navTabs: List<NavTab>

    override fun viewBindingInflate(inflater: LayoutInflater?): ActivityMainBinding {
        return ActivityMainBinding.inflate(inflater!!)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 直接以 MainActivity 作为桌面入口：若启用了纯任务/纯客户端模式则直接分流
        if (SettingUtils.enablePureTaskMode) {
            ActivityUtils.startActivity(TaskActivity::class.java)
            finish()
            return
        }
        if (SettingUtils.enablePureClientMode) {
            ActivityUtils.startActivity(ClientActivity::class.java)
            finish()
            return
        }

        initData()
        initViews()

        // 首次安装未同意隐私协议时，在首页弹出确认弹窗（替代原 SplashActivity 逻辑）
        if (!SettingUtils.isAgreePrivacy) {
            showPrivacyDialog(this) { dialog: MaterialDialog, _: DialogAction? ->
                dialog.dismiss()
                SettingUtils.isAgreePrivacy = true
            }
        }

        //不在最近任务列表中显示
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && SettingUtils.enableExcludeFromRecents) {
            val am = App.context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            am.let {
                val tasks = it.appTasks
                if (!tasks.isNullOrEmpty()) {
                    tasks[0].setExcludeFromRecents(true)
                }
            }
        }

        //检查通知权限是否获取
        XXPermissions.with(this)
            .permission(PermissionLists.getNotificationServicePermission())
            .permission(PermissionLists.getPostNotificationsPermission())
            .request(object : OnPermissionCallback {
                override fun onResult(grantedList: MutableList<IPermission>, deniedList: MutableList<IPermission>) {
                    val allGranted = deniedList.isEmpty()
                    if (!allGranted) {
                        XToastUtils.error(R.string.tips_notification)
                        return
                    }
                    //启动前台服务
                    if (!ForegroundService.isRunning) {
                        val serviceIntent = Intent(getTopActivity(), ForegroundService::class.java)
                        serviceIntent.action = ACTION_START
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            startForegroundService(serviceIntent)
                        } else {
                            startService(serviceIntent)
                        }
                    }
                }
            })

        //监听已安装App信息列表加载完成事件
        LiveEventBus.get(EVENT_LOAD_APP_LIST, String::class.java).observe(this) {
            if (needToAppListFragment) {
                needToAppListFragment = false
                openNewPage(AppListFragment::class.java)
            }
        }
    }

    override val isSupportSlideBack: Boolean
        get() = false

    private fun initViews() {
        WidgetUtils.clearActivityBackground(this)
        initBottomNav()
    }

    private fun initBottomNav() {
        val b = binding!!
        navTabs = listOf(
            NavTab(b.navLogs, b.navLogsPill, b.navLogsIcon, b.navLogsLabel, LogsFragment::class.java),
            NavTab(b.navRules, b.navRulesPill, b.navRulesIcon, b.navRulesLabel, RulesFragment::class.java),
            NavTab(b.navSenders, b.navSendersPill, b.navSendersIcon, b.navSendersLabel, SendersFragment::class.java),
            NavTab(b.navTasks, b.navTasksPill, b.navTasksIcon, b.navTasksLabel, TasksFragment::class.java),
            NavTab(b.navSettings, b.navSettingsPill, b.navSettingsIcon, b.navSettingsLabel, SettingsFragment::class.java),
        )
        navTabs.forEachIndexed { index, tab ->
            tab.container.setOnClickListener { selectTab(index) }
        }
        // 默认打开「日志」页
        selectTab(0)
    }

    fun selectTab(index: Int) {
        if (index !in navTabs.indices || index == currentTabIndex) return
        needToAppListFragment = false
        currentTabIndex = index

        val activeColor = ContextCompat.getColor(this, R.color.ui_brand_primary)
        val inactiveColor = ContextCompat.getColor(this, R.color.ui_text_secondary)

        navTabs.forEachIndexed { i, tab ->
            val selected = i == index
            tab.pill.isSelected = selected
            val tint = if (selected) activeColor else inactiveColor
            ImageViewCompat.setImageTintList(tab.icon, ColorStateList.valueOf(tint))
            tab.label.setTextColor(tint)
            tab.label.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }

        updateStatusBarForTab(index)

        // 无左右滑动动画，切换 TabItem 直接进入对应页面
        openPage(
            CoreSwitchBean(navTabs[index].pageClass)
                .setAddToBackStack(false)
                .setAnim(CoreAnim.none)
        )
    }

    private fun updateStatusBarForTab(index: Int) {
        val isLightHeader = index == 0
        window.statusBarColor = ContextCompat.getColor(
            this,
            if (isLightHeader) R.color.ui_page_bg else R.color.ui_brand_primary
        )
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = isLightHeader
    }

    private fun initData() {
        //仅当开启自动检查且有网络时自动检查更新/获取提示
        if (SettingUtils.autoCheckUpdate && NetworkUtils.isHaveInternet()) {
            showTips(this)
            XUpdateInit.checkUpdate(this, false)
        }
    }

    // 按返回键：销毁 Activity 释放 UI 视图树与 GPU 渲染线程（后台由 ForegroundService + NotificationService 无头常驻）
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        finish()
    }

    /**
     * 打开 Frpc 内网穿透页面（复用原有动态库检查与下载逻辑）
     */
    fun openFrpcPage() {
        if (App.FrpclibInited) {
            openNewPage(FrpcFragment::class.java)
            return
        }

        val title = if (!FileUtils.isFileExists(filesDir.absolutePath + "/libs/libgojni.so")) {
            String.format(getString(R.string.frpclib_download_title), FRPC_LIB_VERSION)
        } else {
            getString(R.string.frpclib_version_mismatch)
        }

        MaterialDialog.Builder(this)
            .title(title)
            .content(R.string.download_frpc_tips)
            .positiveText(R.string.lab_yes)
            .negativeText(R.string.lab_no)
            .onPositive { _: MaterialDialog?, _: DialogAction? ->
                downloadFrpcLib()
            }
            .show()
    }

    /**
     * 打开已安装应用列表页面（复用原有权限检查与 LoadAppListWorker 异步加载逻辑）
     */
    fun openAppListPage() {
        XXPermissions.with(this)
            .permission(PermissionLists.getGetInstalledAppsPermission())
            .request(object : OnPermissionCallback {
                override fun onResult(grantedList: MutableList<IPermission>, deniedList: MutableList<IPermission>) {
                    val allGranted = deniedList.isEmpty()
                    if (!allGranted) {
                        val doNotAskAgain = XXPermissions.isDoNotAskAgainPermissions(getTopActivity(), deniedList)
                        if (doNotAskAgain) {
                            XXPermissions.startPermissionActivity(getContext(), deniedList)
                        }
                        XToastUtils.error(R.string.tips_get_installed_apps)
                        return
                    }
                    if (App.UserAppList.isEmpty() && App.SystemAppList.isEmpty()) {
                        XToastUtils.info(getString(R.string.loading_app_list))
                        val request = OneTimeWorkRequestBuilder<LoadAppListWorker>().build()
                        WorkManager.getInstance(getContext()).enqueue(request)
                        needToAppListFragment = true
                        return
                    }
                    openNewPage(AppListFragment::class.java)
                }
            })
    }

    //动态加载FrpcLib
    private fun downloadFrpcLib() {
        val cpuAbi = when (Build.CPU_ABI) {
            "x86" -> "x86"
            "x86_64" -> "x86_64"
            "arm64-v8a" -> "arm64-v8a"
            else -> "armeabi-v7a"
        }

        val libPath = filesDir.absolutePath + "/libs"
        val soFile = File(libPath)
        if (!soFile.exists()) soFile.mkdirs()
        val downloadUrl = String.format(FRPC_LIB_DOWNLOAD_URL, FRPC_LIB_VERSION, cpuAbi)
        val mContext = this
        val dialog: MaterialDialog = MaterialDialog.Builder(mContext)
            .title(String.format(getString(R.string.frpclib_download_title), FRPC_LIB_VERSION))
            .content(getString(R.string.frpclib_download_content))
            .contentGravity(GravityEnum.CENTER)
            .progress(false, 0, true)
            .progressNumberFormat("%2dMB/%1dMB")
            .build()

        XHttp.downLoad(downloadUrl)
            .ignoreHttpsCert()
            .savePath(cacheDir.absolutePath)
            .execute(object : DownloadProgressCallBack<String?>() {
                override fun onStart() {
                    dialog.show()
                }

                override fun onError(e: ApiException) {
                    dialog.dismiss()
                    XToastUtils.error(e.message.toString())
                }

                override fun update(bytesRead: Long, contentLength: Long, done: Boolean) {
                    Log.d(TAG, "onProgress: bytesRead=$bytesRead, contentLength=$contentLength")
                    dialog.maxProgress = (contentLength / 1048576L).toInt()
                    dialog.setProgress((bytesRead / 1048576L).toInt())
                }

                override fun onComplete(srcPath: String) {
                    dialog.dismiss()
                    Log.d(TAG, "srcPath = $srcPath")

                    val srcFile = File(srcPath)
                    val destFile = File("$libPath/libgojni.so")
                    FileUtils.moveFile(srcFile, destFile, null)

                    MaterialDialog.Builder(this@MainActivity)
                        .iconRes(R.drawable.ic_menu_frpc)
                        .title(R.string.menu_frpc)
                        .content(R.string.download_frpc_tips2)
                        .cancelable(false)
                        .positiveText(R.string.confirm)
                        .onPositive { _: MaterialDialog?, _: DialogAction? ->
                            restartApplication()
                        }
                        .show()
                }
            })
    }
}
