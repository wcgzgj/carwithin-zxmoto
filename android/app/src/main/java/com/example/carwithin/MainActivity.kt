package com.example.carwithin

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.remember
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.carwithin.ui.theme.CarWithinTheme
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlin.math.min
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as UiColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var projection by mutableStateOf<ProjectionService?>(null)
    private var wifiPermissionDenied by mutableStateOf(false)
    private var bound = false
    private var resumed by mutableStateOf(false)
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            projection = (binder as ProjectionService.LocalBinder).service
        }

        override fun onServiceDisconnected(name: ComponentName) {
            projection = null
        }
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasWifiPermission()) {
            wifiPermissionDenied = false
            projection?.scan()
        } else {
            projection?.record("请授予附近 Wi-Fi 设备或精确位置权限，然后重新扫描")
            wifiPermissionDenied = true
        }
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    private fun isIgnoringBatteryOptimizations(): Boolean {
        val manager = getSystemService(android.os.PowerManager::class.java) ?: return false
        return manager.isIgnoringBatteryOptimizations(packageName)
    }
    private fun requestIgnoreBatteryOptimizations() {
        val intent = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(android.net.Uri.parse("package:$packageName"))
        runCatching { startActivity(intent) }.onFailure {
            open("package:$packageName", android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        }
    }
    private val scanner = registerForActivityResult(ScanContract()) { result ->
        val contents = result.contents
        if (contents.isNullOrBlank()) return@registerForActivityResult
        val qr = InstrumentQrParser.parse(contents)
        if (qr == null) {
            android.widget.Toast.makeText(this, "无法识别这个二维码", android.widget.Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        projection?.importInstrumentQr(qr)
    }
    private var pendingVehicleScan = false
    private var pendingVehiclePair: NinebotVehicle? = null
    private val vehiclePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val scan = pendingVehicleScan
        val pair = pendingVehiclePair
        pendingVehicleScan = false
        pendingVehiclePair = null
        if (NinebotVehicleBle.permissions(scan).all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            if (scan) projection?.vehicleBle?.scan()
            else if (pair != null) projection?.vehicleBle?.pair(pair)
        } else {
            projection?.record("请在应用权限中允许九号车辆蓝牙访问")
            android.widget.Toast.makeText(this, "请允许九号车辆蓝牙权限", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestVehicleAccess(vehicle: NinebotVehicle? = null) {
        val scan = vehicle == null
        val missing = NinebotVehicleBle.permissions(scan).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) {
            if (vehicle == null) projection?.vehicleBle?.scan() else projection?.vehicleBle?.pair(vehicle)
        } else {
            pendingVehicleScan = scan
            pendingVehiclePair = vehicle
            vehiclePermissions.launch(missing.toTypedArray())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        DiagnosticLog.init(this)
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                DiagnosticLog.appendNow("CRASH ${thread.name}: ${error.javaClass.name}: ${error.message}")
                error.stackTrace.take(24).forEach { DiagnosticLog.appendNow("  at $it") }
            }
            previousHandler?.uncaughtException(thread, error)
        }
        bound = bindService(Intent(this, ProjectionService::class.java), connection, Context.BIND_AUTO_CREATE)
        setContent { CarWithinTheme { Interface() } }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    private enum class Page { HOME, SETTINGS, OUTPUT, ABOUT, HISTORY, DIAGNOSTICS, COFFEE, THANKS, SUPPORT_INFO, FULLSCREEN }

    @Composable
    private fun Interface() {
        var page by rememberSaveable { mutableStateOf(Page.HOME) }
        var outputParent by rememberSaveable { mutableStateOf(Page.HOME) }
        var coffeeFromSettings by rememberSaveable { mutableStateOf(false) }
        var supportRoot by rememberSaveable { mutableStateOf(Page.COFFEE) }
        fun showOutput(parent: Page) {
            outputParent = parent
            page = Page.OUTPUT
        }
        fun depth(destination: Page) = when (destination) {
            Page.HOME -> 0
            Page.OUTPUT -> if (outputParent == Page.SETTINGS) 2 else 1
            Page.SETTINGS, Page.FULLSCREEN -> 1
            Page.ABOUT, Page.DIAGNOSTICS -> 2
            Page.COFFEE, Page.THANKS -> (if (supportRoot == Page.THANKS) 3 else 2) + if (destination == supportRoot) 0 else 1
            Page.HISTORY -> 3
            Page.SUPPORT_INFO -> if (supportRoot == Page.COFFEE) 3 else 5
        }
        var automatic by remember {
            mutableStateOf(getSharedPreferences("android_updates", MODE_PRIVATE).getBoolean("enabled", true))
        }
        var checking by remember { mutableStateOf(false) }
        var result by remember { mutableStateOf<UpdateResult?>(null) }
        val service = projection
        val state = service?.state?.collectAsState()?.value ?: ProjectionState()
        val pageState = rememberSaveableStateHolder()
        val idle = service != null && !state.carLifeRunning && !state.outputRunning && !state.connecting
        fun check(manual: Boolean) {
            if (checking) return
            checking = true
            lifecycleScope.launch {
                try {
                    val update = AndroidUpdates.inspect()
                    AndroidUpdates.markChecked(this@MainActivity, true)
                    val current = projection?.state?.value
                    val stillIdle = current != null && !current.carLifeRunning && !current.outputRunning && !current.connecting
                    if (manual || (resumed && stillIdle && automatic && update != null &&
                            update.build > BuildConfig.VERSION_CODE && update.minSdk <= Build.VERSION.SDK_INT)) {
                        val title = when {
                            update == null -> "尚无 Android 发布"
                            update.build <= BuildConfig.VERSION_CODE -> "已是最新版本"
                            update.minSdk > Build.VERSION.SDK_INT -> "发现更新 · 系统版本不兼容"
                            else -> "发现 Android 更新"
                        }
                        result = UpdateResult(title, update?.notes.orEmpty().ifBlank {
                            if (update == null) "公开发布后，可在这里查看版本与下载入口。" else update.release.name
                        }, update)
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    AndroidUpdates.markChecked(this@MainActivity, false)
                    if (manual) result = UpdateResult("检查更新失败", failure.message ?: "请稍后重试")
                } finally {
                    checking = false
                }
            }
        }
        LaunchedEffect(resumed, idle, automatic, checking, page) {
            if (resumed && idle && automatic && !checking && page == Page.HOME && AndroidUpdates.isDue(this@MainActivity)) {
                delay(2_000)
                check(false)
            }
        }
        fun back() {
            page = when (page) {
                Page.ABOUT, Page.DIAGNOSTICS -> Page.SETTINGS
                Page.HISTORY -> Page.ABOUT
                Page.SUPPORT_INFO -> supportRoot
                Page.COFFEE, Page.THANKS -> if (page != supportRoot) supportRoot
                    else if (supportRoot == Page.THANKS) Page.ABOUT else Page.SETTINGS
                Page.OUTPUT -> outputParent
                else -> Page.HOME
            }
        }
        BackHandler(page != Page.HOME) { back() }
        if (page == Page.FULLSCREEN && service != null) {
            // 按可用空间等比缩放，横屏时不再把画面裁掉。
            BoxWithConstraints(Modifier.fillMaxSize().background(UiColor(0xFF030819))) {
                val ratio = if (state.height > 0) state.width.toFloat() / state.height else 16f / 9f
                val fittedWidth = min(maxWidth.value, maxHeight.value * ratio)
                val fittedHeight = fittedWidth / ratio
                AndroidView(
                    modifier = Modifier.align(Alignment.Center).size(fittedWidth.dp, fittedHeight.dp),
                    factory = { PreviewView(it, service) },
                )
                TextButton(onClick = { back() }, modifier = Modifier.align(Alignment.TopStart).statusBarsPadding()) {
                    Text("‹ 完成", color = UiColor.White)
                }
            }
        } else {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                topBar = {
                    Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
                        .statusBarsPadding().heightIn(min = 58.dp).padding(horizontal = 16.dp)) {
                        val title = when (page) {
                            Page.HOME -> "CarWithin"
                            Page.SETTINGS -> "设置"
                            Page.OUTPUT -> "输出设置"
                            Page.ABOUT -> "关于"
                            Page.HISTORY -> "版本记录"
                            Page.DIAGNOSTICS -> "诊断与实验"
                            Page.COFFEE -> "请我喝杯咖啡"
                            Page.THANKS -> "赞赏与支持"
                            Page.SUPPORT_INFO -> "名单说明"
                            Page.FULLSCREEN -> "CarLife"
                        }
                        Text(title, modifier = Modifier.align(Alignment.Center).padding(horizontal = 56.dp),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        if (page != Page.HOME && page != Page.SETTINGS) {
                            NavigationButton(Icons.AutoMirrored.Outlined.ArrowBack, "返回",
                                Modifier.align(Alignment.CenterStart), onClick = ::back)
                        }
                        when (page) {
                            Page.HOME -> NavigationButton(Icons.Outlined.Settings, "设置",
                                Modifier.align(Alignment.CenterEnd)) { page = Page.SETTINGS }
                            Page.SETTINGS -> NavigationButton(Icons.Outlined.Check, "完成",
                                Modifier.align(Alignment.CenterEnd), primary = true, onClick = ::back)
                            Page.COFFEE, Page.THANKS -> NavigationButton(Icons.Outlined.Info, "名单说明",
                                Modifier.align(Alignment.CenterEnd)) { page = Page.SUPPORT_INFO }
                            else -> Unit
                        }
                    }
                },
            ) { padding ->
                AnimatedContent(
                    targetState = page,
                    modifier = Modifier.fillMaxSize().padding(padding).clipToBounds(),
                    transitionSpec = {
                        val direction = if (depth(targetState) >= depth(initialState)) 1 else -1
                        (slideInHorizontally(tween(250, easing = FastOutSlowInEasing)) { direction * it / 5 } +
                            fadeIn(tween(200))) togetherWith
                            (slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { -direction * it / 7 } +
                                fadeOut(tween(140)))
                    },
                    label = "CarWithin page transition",
                ) { visiblePage ->
                    pageState.SaveableStateProvider(visiblePage.name) {
                        if (visiblePage == Page.COFFEE || visiblePage == Page.THANKS) {
                            SupportContent(
                                coffee = visiblePage == Page.COFFEE,
                                autoOpenAlipay = page == Page.COFFEE && visiblePage == page && coffeeFromSettings,
                            )
                            return@SaveableStateProvider
                        }
                        Column(
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                                .padding(horizontal = 20.dp, vertical = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(22.dp),
                        ) {
                            when (visiblePage) {
                                Page.HOME -> {
                                    if (service == null) Text("正在启动投屏服务…")
                                    else Home(service, state, { showOutput(Page.HOME) }, { page = Page.FULLSCREEN }, visiblePage == page)
                                }
                                Page.OUTPUT -> if (service != null) Output(service, state)
                                Page.SETTINGS -> {
                                    Group("连接与输出") {
                                        Setting(Icons.AutoMirrored.Outlined.List, Orange, "使用说明") {
                                            result = UpdateResult("使用说明",
                                                "1. 打开手机 Wi-Fi，让仪表进入投屏模式。\n\n" +
                                                    "2. 在输出设置中选择车型、扫描并连接仪表。按系统提示授予附近设备或位置权限。\n\n" +
                                                    "3. 回首页启动本机 CarLife。连接后还可以用动态测试图检查仪表。")
                                        }
                                        Rule()
                                        Setting(ImageVector.vectorResource(R.drawable.ic_wifi), Blue, "Wi-Fi 与网络") {
                                            open("", android.provider.Settings.ACTION_WIFI_SETTINGS)
                                        }
                                        Rule()
                                        if (service != null) ModelSelector(service, state)
                                        else Setting(ImageVector.vectorResource(R.drawable.ic_output_screen), Indigo, "当前输出", state.model.title, enabled = false)
                                        Rule()
                                        Setting(Icons.Outlined.Settings, Indigo, "输出设置") { showOutput(Page.SETTINGS) }
                                    }
                                    Group("CarLife") {
                                        var expanded by remember { mutableStateOf(false) }
                                        Box {
                                            Setting(ImageVector.vectorResource(R.drawable.ic_frame_speed), Green, "画面", "${state.fps} FPS",
                                                enabled = idle, selector = true) { expanded = true }
                                            DropdownMenu(expanded, { expanded = false }) {
                                                listOf(20, 25, 30).forEach { fps ->
                                                    DropdownMenuItem(text = { Text("$fps FPS") }, onClick = {
                                                        service?.selectFps(fps)
                                                        expanded = false
                                                    })
                                                }
                                            }
                                        }
                                        if (state.model == InstrumentModel.ZXMOTO) {
                                            var fillExpanded by remember { mutableStateOf(false) }
                                            Box {
                                                Setting(ImageVector.vectorResource(R.drawable.ic_output_screen), Green, "820 画面",
                                                    if (state.zxmotoFill) "铺满（轻微拉伸）" else "保持比例（黑边）",
                                                    enabled = idle, selector = true) { fillExpanded = true }
                                                DropdownMenu(fillExpanded, { fillExpanded = false }) {
                                                    listOf(true, false).forEach { fill ->
                                                        DropdownMenuItem(
                                                            text = { Text(if (fill) "铺满画面（轻微拉伸）" else "保持比例（两侧黑边）") },
                                                            onClick = {
                                                                service?.selectFill(fill)
                                                                fillExpanded = false
                                                            })
                                                    }
                                                }
                                            }
                                        }
                                        if (state.model == InstrumentModel.ZXMOTO) {
                                            Setting(ImageVector.vectorResource(R.drawable.ic_frame_speed), Green, "硬解直通（实验）",
                                                if (state.zxmotoHardware) "已启用，重新开始投屏后生效" else "关闭（使用软解）",
                                                enabled = idle) {
                                                service?.selectHardware(!state.zxmotoHardware)
                                            }
                                        }
                                        Text("用于本机 CarLife 与九号 5 寸。其他仪表使用各自的投屏预设。",
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Group("后台与保活") {
                                        val powerSave = getSystemService(android.os.PowerManager::class.java)?.isPowerSaveMode == true
                                        val ignoring = isIgnoringBatteryOptimizations()
                                        val granted = Build.VERSION.SDK_INT < 33 ||
                                            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                                        val issues = listOf(!ignoring, !granted, powerSave).count { it }
                                        var showKeepAlive by remember { mutableStateOf(false) }
                                        var showLockGuide by remember { mutableStateOf(false) }
                                        Setting(ImageVector.vectorResource(R.drawable.ic_battery), Green, "保活检测",
                                            if (issues == 0) "全部就绪" else "$issues 项待设置") { showKeepAlive = true }
                                        Rule()
                                        Setting(ImageVector.vectorResource(R.drawable.ic_bell), Orange, "通知权限",
                                            if (granted) "已允许" else "未允许") { ensureNotificationPermission() }
                                        Rule()
                                        Setting(Icons.Outlined.Warning, Red, "省电模式",
                                            if (powerSave) "已开启，可能影响投屏" else "未开启") {
                                            open("", android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS)
                                        }
                                        Rule()
                                        Setting(Icons.Outlined.Lock, Indigo, "最近任务锁定", "查看设置步骤") { showLockGuide = true }
                                        if (showKeepAlive) {
                                            KeepAliveGuideDialog(ignoring, granted, powerSave, dismiss = { showKeepAlive = false })
                                        }
                                        if (showLockGuide) {
                                            LockGuideDialog(dismiss = { showLockGuide = false })
                                        }
                                    }
                                    Group("更新") {
                                        Setting(Icons.Outlined.Refresh, Blue, "自动检查更新", trailing = {
                                            Switch(automatic, onCheckedChange = {
                                                automatic = it
                                                getSharedPreferences("android_updates", MODE_PRIVATE).edit()
                                                    .putBoolean("enabled", it).apply()
                                            })
                                        })
                                    }
                                    Group("支持") {
                                        Setting(Icons.Outlined.FavoriteBorder, Red, "关注作者", "抖音", external = true) { open("https://v.douyin.com/x64M2NbYj0A/") }
                                        Rule()
                                        Setting(ImageVector.vectorResource(R.drawable.ic_support_coffee), Orange, "请我喝杯咖啡", "支付宝") {
                                            supportRoot = Page.COFFEE
                                            coffeeFromSettings = true
                                            page = Page.COFFEE
                                        }
                                        Rule()
                                        Setting(Icons.Outlined.Build, Indigo, "诊断与实验") { page = Page.DIAGNOSTICS }
                                        Rule()
                                        Setting(Icons.Outlined.Info, Blue, "关于", BuildConfig.VERSION_NAME) { page = Page.ABOUT }
                                    }
                                }
                                Page.ABOUT -> {
                                    Group {
                                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Image(painterResource(R.drawable.carwithin_ios_icon), null,
                                                Modifier.size(76.dp).clip(RoundedCornerShape(16.dp)))
                                            Text("CarWithin", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
                                            Text("版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）",
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text("在 Android 手机上运行本机 CarLife，并把画面投送到兼容仪表。",
                                                modifier = Modifier.padding(top = 4.dp), textAlign = TextAlign.Center,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                style = MaterialTheme.typography.bodyMedium)
                                        }
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Group {
                                            Setting(Icons.Outlined.Share, Indigo, "GitHub 项目", external = true) { open(AndroidUpdates.REPO) }
                                            Rule()
                                            Setting(Icons.Outlined.Refresh, Blue, "检查更新", if (checking) "正在检查" else null,
                                                enabled = !checking, chevron = false) { check(true) }
                                            Rule()
                                            Setting(Icons.Outlined.DateRange, Purple, "版本记录", chevron = false) { page = Page.HISTORY }
                                            Rule()
                                            Setting(Icons.Outlined.FavoriteBorder, Orange, "赞赏与支持") {
                                                supportRoot = Page.THANKS
                                                coffeeFromSettings = false
                                                page = Page.THANKS
                                            }
                                        }
                                        Text("Copyright © 2026 xmz28", Modifier.padding(horizontal = 18.dp),
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        TextButton(onClick = {
                                            val text = listOf("CarNine-NOTICE.txt", "KCP-LICENSE.txt").joinToString("\n\n") { file ->
                                                assets.open("licenses/$file").bufferedReader().use { it.readText() }
                                            }
                                            result = UpdateResult("第三方许可", text)
                                        }) { Text("第三方许可") }
                                    }
                                }
                                Page.HISTORY -> History { release ->
                                    result = UpdateResult(release.name, release.notes.ifBlank { release.tag }, url = release.url)
                                }
                                Page.DIAGNOSTICS -> {
                                    Group("CarLife") {
                                        Setting(Icons.AutoMirrored.Outlined.ArrowForward, Blue, "仅连接 CarLife", enabled = !state.carLifeRunning && service != null) {
                                            service?.startCarLife()
                                        }
                                    }
                                    Group("连接日志") {
                                        Setting(Icons.Outlined.Share, Indigo, "分享日志",
                                            enabled = state.logs.isNotEmpty()) {
                                            shareLog(state, service)
                                        }
                                        if (state.logs.isEmpty()) Text("暂无日志", Modifier.padding(16.dp))
                                        else state.logs.forEach { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
                                            style = MaterialTheme.typography.bodySmall) }
                                    }
                                }
                                Page.COFFEE, Page.THANKS -> Unit
                                Page.SUPPORT_INFO -> SupportInfo()
                                Page.FULLSCREEN -> Unit
                            }
                        }
                    }
                }
            }
        }
        result?.let { detail ->
            AlertDialog(
                onDismissRequest = { result = null },
                title = { Text(detail.title) },
                text = {
                    Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        detail.update?.let { Text("Android ${it.version}（${it.build}）", fontWeight = FontWeight.Bold) }
                        Text(detail.message)
                    }
                },
                confirmButton = {
                    val update = detail.update
                    when {
                        update != null && update.build > BuildConfig.VERSION_CODE && update.minSdk <= Build.VERSION.SDK_INT ->
                            TextButton(onClick = { result = null; open(update.download) }) { Text("下载 APK") }
                        update != null -> TextButton(onClick = { result = null; open(update.release.url) }) { Text("发布详情") }
                        detail.url != null -> TextButton(onClick = { result = null; open(detail.url) }) { Text("打开链接") }
                        else -> TextButton(onClick = { result = null }) { Text("完成") }
                    }
                },
                dismissButton = if (detail.update != null || detail.url != null) {
                    { TextButton(onClick = { result = null }) { Text("关闭") } }
                } else null,
            )
        }
    }

    private data class UpdateResult(
        val title: String,
        val message: String,
        val update: AndroidUpdates.Update? = null,
        val url: String? = null,
    )

    @Composable
    private fun History(show: (AndroidUpdates.Release) -> Unit) {
        var items by remember { mutableStateOf<List<AndroidUpdates.Release>?>(null) }
        var failed by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            try {
                items = AndroidUpdates.history()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            }
        }
        Group {
            when {
                failed -> Text("加载失败，请稍后重试", Modifier.padding(16.dp))
                items == null -> Text("正在读取 Android 发布…", Modifier.padding(16.dp))
                items.orEmpty().isEmpty() -> Text("暂无 Android 发布记录", Modifier.padding(16.dp))
                else -> items.orEmpty().forEachIndexed { index, release ->
                    if (index > 0) Rule()
                    Setting(Icons.Outlined.DateRange, Blue, release.name) { show(release) }
                }
            }
            Rule()
            Setting(Icons.Outlined.Share, Indigo, "在 GitHub 查看", external = true) { open(AndroidUpdates.REPO + "/releases") }
        }
    }

    @Composable
    private fun Home(
        service: ProjectionService, state: ProjectionState, showOutput: () -> Unit, fullScreen: () -> Unit, showLiveSurface: Boolean,
    ) {
        val colors = MaterialTheme.colorScheme
        val carPlusAvailable = remember { packageManager.getLaunchIntentForPackage("com.oplus.ocar") != null }
        Group {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(ImageVector.vectorResource(R.drawable.ic_output_screen), null, tint = colors.primary,
                        modifier = Modifier.size(32.dp))
                    Column(Modifier.weight(1f)) {
                        Text("本机 CarLife", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text("版本 ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant)
                    }
                    if (state.carLifeRunning) TextButton(onClick = fullScreen) { Text("全屏") }
                }
                Text("使用手机自带的兼容车联组件运行 CarLife，并在本机查看画面。",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                Surface(color = colors.primaryContainer, contentColor = colors.onPrimaryContainer,
                    shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).background(colors.primary, CircleShape))
                        Text(
                            when {
                                state.carLifeRunning -> state.source
                                carPlusAvailable -> "准备就绪"
                                else -> "需要兼容车联组件"
                            },
                            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Text("当前输出  ${state.model.title}", style = MaterialTheme.typography.bodyMedium)
                Button(
                    onClick = {
                        if (state.carLifeRunning) service.stopCarLife()
                        else {
                            ensureNotificationPermission()
                            service.startCarLife(withInstrument = true, canReconnect = hasWifiPermission())
                            openCarPlus(this@MainActivity, service)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    shape = RoundedCornerShape(15.dp),
                ) {
                    Icon(if (state.carLifeRunning) ImageVector.vectorResource(R.drawable.ic_stop_screen)
                        else Icons.Outlined.PlayArrow, null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (state.carLifeRunning) "停止 CarLife" else "启动本机 CarLife", textAlign = TextAlign.Center)
                }
                if (state.model.directTcp) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "CarLife 若停在启动页：手机预览里如有“无法播放音频”弹窗，点全屏预览中的「知道了」；或连接车机蓝牙。",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = { open("", android.provider.Settings.ACTION_BLUETOOTH_SETTINGS) }) {
                            Text("蓝牙设置")
                        }
                    }
                }
                if (state.carLifeRunning && showLiveSurface) {
                    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
                    Box(
                        Modifier.fillMaxWidth().height(screenHeight * 0.40f)
                            .clip(RoundedCornerShape(14.dp)).background(UiColor(0xFF080F24)),
                        contentAlignment = Alignment.Center,
                    ) {
                        // 高度受限时等比缩放并留黑边，避免 CarLife 画面被屏幕裁掉。
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            val ratio = if (state.height > 0) state.width.toFloat() / state.height else 16f / 9f
                            val fittedWidth = min(maxWidth.value, maxHeight.value * ratio)
                            Box(Modifier.align(Alignment.Center).size(fittedWidth.dp, (fittedWidth / ratio).dp)) {
                                AndroidView(modifier = Modifier.fillMaxSize(), factory = { PreviewView(it, service) })
                            }
                        }
                    }
                }
            }
        }
        Group {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(ImageVector.vectorResource(R.drawable.ic_output_screen), null, tint = colors.tertiary)
                    Text("摩托车仪表连接", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                Text(
                    when {
                        state.connecting -> "连接期间请保持仪表在投屏页面。"
                        state.connected -> state.output
                        else -> "让仪表进入投屏模式，再到连接设置扫描并选择仪表。"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(state.connection, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                FilledTonalButton(onClick = showOutput, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = colors.primaryContainer, contentColor = colors.primary,
                    )) {
                    Text("连接设置")
                }
            }
        }
    }

    @Composable
    private fun ModelSelector(service: ProjectionService, state: ProjectionState) {
        var expanded by remember { mutableStateOf(false) }
        Box {
            Setting(ImageVector.vectorResource(R.drawable.ic_output_screen), Indigo, "当前输出", state.model.title,
                enabled = !state.connected && !state.connecting, selector = true) { expanded = true }
            DropdownMenu(expanded, { expanded = false }) {
                InstrumentModel.entries.forEach { model ->
                    DropdownMenuItem(text = { Text(model.title) }, onClick = {
                        service.selectModel(model)
                        expanded = false
                    })
                }
            }
        }
    }

    @Composable
    private fun Output(service: ProjectionService, state: ProjectionState) {
        // 进入输出设置且尚未连接时，自动扫描一次附近的仪表。
        LaunchedEffect(Unit) {
            val current = service.state.value
            if (!current.connected && !current.connecting && !current.outputRunning && hasWifiPermission()) {
                service.scan()
            }
        }
        var editingArea by remember(state.model) { mutableStateOf(false) }
        var editingAddress by remember(state.model) { mutableStateOf(false) }
        var editingHotspot by remember(state.model) { mutableStateOf(false) }
        Group("输出设置") {
            ModelSelector(service, state)
            Rule()
            Setting(Icons.Outlined.Build, Gray, "显示区域", enabled = !state.outputRunning) { editingArea = true }
            Rule()
            Setting(Icons.Outlined.CheckCircle, Blue, state.connection)
            if (state.model.directTcp) {
                Rule()
                Setting(Icons.Outlined.LocationOn, Indigo, "仪表地址", service.instrumentAddress(),
                    enabled = !state.outputRunning) { editingAddress = true }
                Rule()
                Setting(ImageVector.vectorResource(R.drawable.ic_wifi), Blue, "仪表热点", service.hotspotSsid().ifEmpty { "未设置" },
                    enabled = !state.outputRunning) {
                    if (!hasWifiPermission()) requestWifiPermission()
                    editingHotspot = true
                }
                Rule()
                Setting(Icons.Outlined.Share, Indigo, "扫码导入车机信息", enabled = !state.outputRunning) {
                    scanner.launch(
                        ScanOptions()
                            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            .setPrompt("扫描车机屏幕上的二维码")
                            .setBeepEnabled(false)
                            .setOrientationLocked(false)
                    )
                }
                Rule()
                Setting(Icons.Outlined.Refresh, Blue, "使用当前 Wi-Fi 网关", enabled = !state.outputRunning) {
                    service.useCurrentWifiGateway()
                }
            }
            if (!state.connected && !state.connecting) {
                Rule()
                Setting(Icons.Outlined.Search, Blue, "扫描仪表", onClick = ::scan)
                if (wifiPermissionDenied) {
                    Text("请在应用权限中允许附近 Wi-Fi 设备或精确位置，然后重新扫描。",
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = {
                        open("package:$packageName", android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("打开应用权限设置") }
                }
                state.peers.filter { state.model.matches(it.deviceName) }
                    .sortedBy { it.deviceName.orEmpty() }.forEach { device ->
                        Rule()
                        Setting(ImageVector.vectorResource(R.drawable.ic_output_screen), Indigo, device.deviceName.orEmpty(), device.deviceAddress.orEmpty()) {
                            service.connect(device)
                        }
                    }
            }
            if (state.connected || state.connecting) {
                Rule()
                Setting(Icons.Outlined.Close, Red, "断开仪表", onClick = service::disconnect)
            }
            Rule()
            Setting(
                Icons.Outlined.Refresh, Blue, "记住并自动连接",
                detail = if (state.autoConnect) "已开启" else "关闭",
                trailing = {
                    Switch(checked = state.autoConnect, onCheckedChange = {
                        ensureNotificationPermission()
                        service.setAutoConnect(it)
                    })
                },
            )
        }
        Text(
            "开启后每 20 秒扫描一次 Wi-Fi Direct（耗电会增加）：识别到记住的仪表会自动连接并启动 CarLife；离开仪表 3 分钟后自动停止 CarLife。",
            Modifier.padding(horizontal = 8.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        if (state.model.supportsVehicleBle) VehiclePairing(service, state)
        Group("投屏") {
            Text(state.output, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            Rule()
            if (state.outputRunning) {
                Setting(ImageVector.vectorResource(R.drawable.ic_stop_screen), Red, "停止仪表投屏") { service.pauseOutput() }
            } else {
                Setting(Icons.Outlined.PlayArrow, Blue, "投送 CarLife", enabled = state.connected && state.carLifeRunning) {
                    service.startOutput(false)
                }
                Rule()
                Setting(ImageVector.vectorResource(R.drawable.ic_test_grid), Orange, "动态测试图", enabled = state.connected) { service.startOutput(true) }
            }
        }
        Text(
            if (state.model.directTcp) "让仪表进入手机互联页面，点「扫描仪表」选择车机的 Wi-Fi Direct 设备；手动地址与热点仅作备用。"
            else "让仪表进入投屏模式，再扫描并选择对应设备。",
            Modifier.padding(horizontal = 8.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
        )
        if (editingArea) {
            OutputDisplayAreaDialog(state.model, service.displayArea(state.model), dismiss = { editingArea = false }) {
                service.saveDisplayArea(state.model, it)
                editingArea = false
            }
        }
        if (editingAddress) {
            InstrumentAddressDialog(service.instrumentAddress(), dismiss = { editingAddress = false }) { address ->
                service.saveInstrumentAddress(address)
                editingAddress = false
            }
        }
        if (editingHotspot) {
            HotspotDialog(
                initialSsid = service.hotspotSsid(),
                initialPassword = service.hotspotPassword(),
                joined = service.hotspotJoined(),
                dismiss = { editingHotspot = false },
                apply = { ssid, password ->
                    service.connectHotspot(ssid, password)
                    editingHotspot = false
                },
                forget = {
                    service.leaveHotspot()
                    editingHotspot = false
                },
            )
        }
    }

    @Composable
    private fun HotspotDialog(
        initialSsid: String,
        initialPassword: String,
        joined: Boolean,
        dismiss: () -> Unit,
        apply: (String, String) -> Unit,
        forget: () -> Unit,
    ) {
        var ssid by remember { mutableStateOf(initialSsid) }
        var password by remember { mutableStateOf(initialPassword) }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("加入仪表热点") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = ssid,
                        onValueChange = { ssid = it.trim() },
                        singleLine = true,
                        label = { Text("热点名称（SSID）") },
                        placeholder = { Text("ZXMOTO-xxxxxx") },
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        singleLine = true,
                        label = { Text("密码（开放热点留空）") },
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    Text("张雪车机的热点只能在应用内申请接入，系统 WLAN 列表里连不上；系统弹出确认框时请点允许。密码只保存在本机应用私有存储。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (joined) {
                        Text("当前已加入该热点", color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { apply(ssid, password) }) { Text(if (joined) "重新连接" else "连接") }
            },
            dismissButton = {
                Row {
                    if (joined) TextButton(onClick = forget) { Text("断开") }
                    TextButton(onClick = dismiss) { Text("取消") }
                }
            },
        )
    }

    @Composable
    private fun InstrumentAddressDialog(initial: String, dismiss: () -> Unit, apply: (String) -> Unit) {
        var text by remember { mutableStateOf(if (initial == "未找到") "" else initial) }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("张雪仪表地址") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { input -> text = input.filter { it.isDigit() || it == '.' } },
                        singleLine = true,
                        label = { Text("IPv4 地址") },
                        placeholder = { Text("192.168.21.1") },
                    )
                    Text("留空则使用当前 Wi-Fi 的默认网关；张雪仪表热点中，网关即仪表地址。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { TextButton(onClick = { apply(text) }) { Text("保存") } },
            dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
        )
    }

    @Composable
    private fun VehiclePairing(service: ProjectionService, state: ProjectionState) {
        val ble by service.vehicleBle.state.collectAsState()
        val available = !state.carLifeRunning && !state.outputRunning
        Group("九号车辆配对") {
            Text(ble.status, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
                color = if (ble.pressButton) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                fontWeight = if (ble.pressButton) FontWeight.Bold else FontWeight.Normal)
            Rule()
            Setting(Icons.Outlined.Search, Blue, "扫描九号车辆", enabled = available && !ble.busy) {
                requestVehicleAccess()
            }
            if (available && ble.busy) {
                Rule()
                Setting(Icons.Outlined.Close, Red, "取消扫描或配对") { service.vehicleBle.cancelPairing() }
            }
            ble.devices.filter { it.address != ble.saved?.address }.forEach { vehicle ->
                Rule()
                Setting(Icons.Outlined.CheckCircle, Indigo, "配对 ${vehicle.name}", vehicle.address,
                    enabled = available && (!ble.busy || ble.scanning)) { requestVehicleAccess(vehicle) }
            }
            ble.saved?.let { vehicle ->
                Rule()
                Setting(Icons.Outlined.CheckCircle, Indigo, "已配对 ${vehicle.name}", enabled = false)
                if (state.connected) {
                    Rule()
                    Setting(Icons.Outlined.Share, Indigo, "将已连接仪表关联到此车辆",
                        enabled = available && !ble.busy) { service.bindConnectedVehicleTarget() }
                }
                Rule()
                Setting(Icons.Outlined.Build, Blue, "重新配对（按 P 键）", enabled = available && !ble.busy) {
                    requestVehicleAccess(vehicle)
                }
                Rule()
                Setting(Icons.Outlined.Close, Red, "删除本机配对", enabled = available && !ble.busy) {
                    service.vehicleBle.forget()
                }
            }
        }
    }

    @Composable
    private fun KeepAliveGuideDialog(
        ignoring: Boolean,
        notified: Boolean,
        powerSave: Boolean,
        dismiss: () -> Unit,
    ) {
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("后台保活") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("连接和投屏期间应用会持有前台服务与唤醒锁，锁屏后仍继续。")
                    Text(if (ignoring) "· 电池优化：已允许后台运行" else "· 电池优化：未允许")
                    Text(if (notified) "· 通知权限：已允许" else "· 通知权限：未允许")
                    Text(if (powerSave) "· 省电模式：已开启，可能限制网络与唤醒" else "· 省电模式：未开启")
                    Text("建议依次完成：")
                    Text("1. 允许后台运行（忽略电池优化）；")
                    Text("2. 应用设置 → 耗电管理 → 允许后台运行/不限制；")
                    Text("3. 系统设置 → 应用 → 自启动 → 允许 CarWithin；")
                    Text("4. 最近任务里锁定 CarWithin 卡片。")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    requestIgnoreBatteryOptimizations()
                    dismiss()
                }) { Text("允许后台运行") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        open("package:$packageName", android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        dismiss()
                    }) { Text("应用设置") }
                    TextButton(onClick = dismiss) { Text("关闭") }
                }
            },
        )
    }

    @Composable
    private fun LockGuideDialog(dismiss: () -> Unit) {
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("最近任务锁定") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("打开最近任务（底部上滑或方块键），找到 CarWithin 卡片：")
                    Text("· ColorOS：卡片下拉或长按，选择「锁定」；")
                    Text("· 其他系统：卡片右上角的锁图标。")
                    Text("锁定后系统「一键清理」不会清掉本应用，投屏更稳定。")
                }
            },
            confirmButton = { TextButton(onClick = dismiss) { Text("知道了") } },
        )
    }

    private fun shareLog(state: ProjectionState, service: ProjectionService?) {
        val text = buildString {
            appendLine("CarWithin " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")")
            appendLine("设备：" + Build.MODEL + " / Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")")
            appendLine("当前输出：" + state.model.title)
            appendLine("连接状态：" + state.connection)
            appendLine("来源：" + state.source)
            appendLine("仪表地址：" + service?.instrumentAddress().orEmpty())
            appendLine("仪表热点：" + service?.hotspotSsid().orEmpty())
            appendLine("---- 内存日志 ----")
            state.logs.forEach { appendLine(it) }
            val persisted = DiagnosticLog.tail(800)
            if (persisted.isNotBlank()) {
                appendLine("---- 持久化日志（最近 800 行）----")
                appendLine(persisted)
            }
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "CarWithin 日志")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching { startActivity(Intent.createChooser(send, "分享日志")) }
            .onFailure {
                android.widget.Toast.makeText(this, "没有可分享的应用", android.widget.Toast.LENGTH_SHORT).show()
            }
    }

    private fun open(url: String, action: String = Intent.ACTION_VIEW) {
        runCatching { startActivity(Intent(action).apply { if (url.isNotEmpty()) data = android.net.Uri.parse(url) }) }
            .onFailure { android.widget.Toast.makeText(this, "找不到可打开此链接的应用", android.widget.Toast.LENGTH_SHORT).show() }
    }


    private fun hasWifiPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
        else Manifest.permission.ACCESS_FINE_LOCATION
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestWifiPermission() {
        permissions.launch(
            if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
        )
    }

    private fun scan() {
        if (hasWifiPermission()) {
            wifiPermissionDenied = false
            projection?.scan()
        } else requestWifiPermission()
    }

    override fun onDestroy() {
        if (bound) unbindService(connection)
        super.onDestroy()
    }

    private fun openCarPlus(activity: Activity, service: ProjectionService) {
        val carPlus = "com.oplus.ocar"
        val direct = Intent().setComponent(ComponentName(carPlus, "$carPlus.CarlifeActivity"))
        if (runCatching { activity.startActivity(direct) }.isSuccess) return
        val menu = packageManager.getLaunchIntentForPackage(carPlus)
        if (menu != null && runCatching { activity.startActivity(menu) }.isSuccess) {
            service.record("已打开 Car+，请进入 CarLife 连接界面")
        } else {
            service.record("无法直接打开 Car+，请从系统车联界面手动进入 CarLife")
        }
    }
}


private val Blue = UiColor(0xFF317BE6)
private val Indigo = UiColor(0xFF584CE2)
private val Orange = UiColor(0xFFB9500D)
private val Red = UiColor(0xFFBA3650)
private val Purple = UiColor(0xFF9E33B7)
private val Green = UiColor(0xFF357E46)
private val Gray = UiColor(0xFF686870)

@Composable
private fun NavigationButton(
    icon: ImageVector, label: String, modifier: Modifier = Modifier, primary: Boolean = false, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    IconButton(onClick, modifier.size(48.dp), colors = IconButtonDefaults.iconButtonColors(
        containerColor = if (primary) colors.primary else colors.surface,
        contentColor = if (primary) colors.onPrimary else colors.onSurface,
    )) { Icon(icon, label) }
}

@Composable
internal fun Group(
    title: String? = null,
    titleStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.titleSmall,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (title != null) Text(title, Modifier.padding(horizontal = 18.dp),
            style = titleStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(shape = RoundedCornerShape(25.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
private fun Rule() = HorizontalDivider(Modifier.padding(start = 65.dp, end = 18.dp),
    color = MaterialTheme.colorScheme.outlineVariant)

@Composable
private fun Setting(
    icon: ImageVector, accent: UiColor, label: String, detail: String? = null,
    enabled: Boolean = true, external: Boolean = false, trailing: (@Composable () -> Unit)? = null,
    selector: Boolean = false, chevron: Boolean = true, onClick: (() -> Unit)? = null,
) {
    val action = if (onClick == null) Modifier else Modifier.clickable(enabled = enabled, onClick = onClick)
    val colors = MaterialTheme.colorScheme
    val detailBelow = LocalDensity.current.fontScale >= 1.3f
    BoxWithConstraints(Modifier.fillMaxWidth().then(action).heightIn(min = 56.dp)
        .padding(horizontal = 18.dp, vertical = 10.dp)) {
        val inlineDetail = !detailBelow && maxWidth >= 255.dp
        val detailWidth = maxWidth * 0.42f
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(29.dp).background(if (enabled) accent else colors.surfaceVariant, RoundedCornerShape(7.dp)),
                contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = if (enabled) UiColor.White else colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyLarge,
                    color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
                if (detail != null && !inlineDetail) Text(detail, style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
            if (detail != null && inlineDetail) Text(detail, Modifier.widthIn(max = detailWidth),
                textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            if (trailing != null) trailing()
            else if (onClick != null && enabled && chevron) Icon(
                when {
                    external -> ImageVector.vectorResource(R.drawable.ic_external_link)
                    selector -> Icons.Outlined.KeyboardArrowDown
                    else -> Icons.AutoMirrored.Outlined.KeyboardArrowRight
                },
                contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(17.dp),
            )
        }
    }
}

private class PreviewView(context: Context, private val service: ProjectionService) :
    SurfaceView(context), SurfaceHolder.Callback {
    private var surface: android.view.Surface? = null
    private var dragging = false
    private var lastX = 0f
    private var lastY = 0f

    init {
        holder.addCallback(this)
        contentDescription = "CarLife 画面与触控区域"
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surface = holder.surface
        service.attachPreview(holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        cancelTouch()
        surface?.let(service::detachPreview)
        surface = null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = send(event, MotionEvent.ACTION_DOWN)
                if (dragging) parent.requestDisallowInterceptTouchEvent(true)
                return dragging
            }
            MotionEvent.ACTION_MOVE -> if (dragging) send(event, MotionEvent.ACTION_MOVE)
            MotionEvent.ACTION_UP -> {
                if (!dragging) return false
                send(event, MotionEvent.ACTION_UP)
                dragging = false
                parent.requestDisallowInterceptTouchEvent(false)
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelTouch()
                return true
            }
        }
        return dragging
    }

    override fun performClick(): Boolean = super.performClick()

    private fun send(event: MotionEvent, action: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        lastX = (event.x / width).coerceIn(0f, 1f)
        lastY = (event.y / height).coerceIn(0f, 1f)
        return service.touch(action, lastX, lastY)
    }

    private fun cancelTouch() {
        if (dragging) {
            service.touch(MotionEvent.ACTION_UP, lastX, lastY)
            parent?.requestDisallowInterceptTouchEvent(false)
            dragging = false
        }
    }
}
