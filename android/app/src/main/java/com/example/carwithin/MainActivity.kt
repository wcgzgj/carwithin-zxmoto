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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.remember
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.text.style.TextOverflow
class MainActivity : ComponentActivity() {
    private var projection by mutableStateOf<ProjectionService?>(null)
    private var wifiPermissionDenied by mutableStateOf(false)
    private var bound = false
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
        val summary = listOfNotNull(
            qr.ssid?.let { "热点 $it" },
            qr.address?.let { "地址 $it" },
        ).joinToString("，")
        android.widget.Toast.makeText(
            this,
            if (summary.isEmpty()) "已导入车机二维码" else "已导入：$summary",
            android.widget.Toast.LENGTH_LONG,
        ).show()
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
        // 应用固定暗色仪表盘主题，强制状态栏/导航栏使用浅色图标。
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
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
        projection?.setActivityVisible(true)
    }

    override fun onPause() {
        projection?.setActivityVisible(false)
        super.onPause()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        projection?.requestPreviewFrame()
    }

    private enum class Page { HOME, SETTINGS, OUTPUT, ABOUT, DIAGNOSTICS, FULLSCREEN }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Interface() {
        var page by rememberSaveable { mutableStateOf(Page.HOME) }
        var outputParent by rememberSaveable { mutableStateOf(Page.HOME) }
        fun showOutput(parent: Page) {
            outputParent = parent
            page = Page.OUTPUT
        }
        fun depth(destination: Page) = when (destination) {
            Page.HOME -> 0
            Page.OUTPUT -> if (outputParent == Page.SETTINGS) 2 else 1
            Page.SETTINGS, Page.FULLSCREEN -> 1
            Page.ABOUT, Page.DIAGNOSTICS -> 2
        }
        var result by remember { mutableStateOf<InfoResult?>(null) }
        val service = projection
        val state = service?.state?.collectAsState()?.value ?: ProjectionState()
        val pageState = rememberSaveableStateHolder()
        val idle = service != null && !state.carLifeRunning && !state.outputRunning && !state.connecting
        fun back() {
            page = when (page) {
                Page.ABOUT, Page.DIAGNOSTICS -> Page.SETTINGS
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
                    if (page != Page.HOME) {
                        val title = when (page) {
                            Page.HOME -> "投屏"
                            Page.SETTINGS -> "设置"
                            Page.OUTPUT -> "输出设置"
                            Page.ABOUT -> "关于"
                            Page.DIAGNOSTICS -> "诊断与实验"
                            Page.FULLSCREEN -> "CarLife"
                        }
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        TopAppBar(
                            modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth(),
                            title = {
                                Text(title, style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.SemiBold)
                            },
                            navigationIcon = {
                                if (page != Page.SETTINGS) IconButton(onClick = ::back) {
                                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回")
                                }
                            },
                            actions = {
                                if (page == Page.SETTINGS) TextButton(onClick = ::back) {
                                    Text("完成", style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.primary)
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.background,
                                titleContentColor = MaterialTheme.colorScheme.onBackground,
                                navigationIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                        }
                    }
                },
                bottomBar = {
                    ShortNavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                        ShortNavigationBarItem(
                            selected = page == Page.HOME,
                            onClick = { page = Page.HOME },
                            icon = { Icon(ImageVector.vectorResource(R.drawable.ic_output_screen), null) },
                            label = { Text("投屏") },
                        )
                        ShortNavigationBarItem(
                            selected = page == Page.OUTPUT,
                            onClick = { showOutput(Page.HOME) },
                            icon = { Icon(ImageVector.vectorResource(R.drawable.ic_wifi), null) },
                            label = { Text("连接") },
                        )
                        ShortNavigationBarItem(
                            selected = page == Page.SETTINGS || page == Page.DIAGNOSTICS || page == Page.ABOUT,
                            onClick = { page = Page.SETTINGS },
                            icon = { Icon(Icons.Outlined.Settings, null) },
                            label = { Text("设置") },
                        )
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
                        if (visiblePage == Page.HOME) {
                            if (service == null) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text("正在启动投屏服务…")
                                }
                            } else {
                                Home(
                                    service, state,
                                    { showOutput(Page.HOME) },
                                    { page = Page.FULLSCREEN },
                                    visiblePage == page,
                                    Modifier.fillMaxSize(),
                                )
                            }
                        } else {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        Column(
                            Modifier.widthIn(max = 680.dp).fillMaxWidth().fillMaxHeight()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 20.dp, vertical = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(22.dp),
                        ) {
                            when (visiblePage) {
                                Page.HOME -> Unit
                                Page.OUTPUT -> if (service != null) Output(service, state)
                                Page.SETTINGS -> {
                                    Group("连接与输出") {
                                        Setting(Icons.AutoMirrored.Outlined.List, Orange, "使用说明") {
                                            result = InfoResult("使用说明",
                                                "1. 打开手机 Wi-Fi，让仪表进入投屏模式。\n\n" +
                                                    "2. 在输出设置中选择车型、扫描并连接仪表。按系统提示授予附近设备或位置权限。\n\n" +
                                                    "3. 回首页启动并投送 CarLife。连接后还可以用动态测试图检查仪表。")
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
                                            Setting(ImageVector.vectorResource(R.drawable.ic_frame_speed), Green, "解码路径",
                                                "单解码硬解（失败自动回退软解）", enabled = false)
                                        }
                                        Text("本机 CarLife 请求帧率；张雪 820 以 CarLife 实际协商为准（通常 20fps），不会为了凑帧率重复编码。",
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
                                    Group("诊断与关于") {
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
                                            Image(painterResource(R.drawable.carwithin_logo), null,
                                                Modifier.size(76.dp).clip(RoundedCornerShape(16.dp)))
                                            Text("ZXMOTO 820", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
                                            Text("版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）",
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text("在 Android 手机上运行本机 CarLife，并把画面投送到兼容仪表。",
                                                modifier = Modifier.padding(top = 4.dp), textAlign = TextAlign.Center,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                style = MaterialTheme.typography.bodyMedium)
                                        }
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("Copyright © 2026 xmz28", Modifier.padding(horizontal = 18.dp),
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        TextButton(onClick = {
                                            val text = listOf("CarNine-NOTICE.txt", "KCP-LICENSE.txt").joinToString("\n\n") { file ->
                                                assets.open("licenses/$file").bufferedReader().use { it.readText() }
                                            }
                                            result = InfoResult("第三方许可", text)
                                        }) { Text("第三方许可") }
                                    }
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
                                Page.FULLSCREEN -> Unit
                            }
                        }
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
                        Text(detail.message)
                    }
                },
                confirmButton = {
                    TextButton(onClick = { result = null }) { Text("完成") }
                },
            )
        }
    }

    private data class InfoResult(
        val title: String,
        val message: String,
    )

    @Composable
    private fun Home(
        service: ProjectionService,
        state: ProjectionState,
        showOutput: () -> Unit,
        fullScreen: () -> Unit,
        showLiveSurface: Boolean,
        modifier: Modifier = Modifier,
    ) {
        val colors = MaterialTheme.colorScheme
        val carPlusAvailable = remember {
            runCatching { packageManager.getPackageInfo("com.oplus.ocar", 0) }.isSuccess
        }
        val running = state.carLifeRunning
        val startOrStop = {
            if (running) service.stopCarLife()
            else {
                ensureNotificationPermission()
                service.startCarLife(withInstrument = true, canReconnect = hasWifiPermission())
                openCarPlus(this@MainActivity, service)
            }
        }
        BoxWithConstraints(
            modifier.fillMaxSize()
                .background(Brush.verticalGradient(listOf(UiColor(0xFF0B1622), colors.background)))
        ) {
            val compactWidth = maxWidth < 420.dp
            // 横屏或高度偏小的窗口：预览放左、操作放右，首屏即可完成主要操作。
            val shortLandscape = maxHeight < 640.dp && maxWidth > maxHeight
            val tightHeight = maxHeight < 700.dp
            val showHintInWide = maxHeight >= 420.dp
            if (shortLandscape) {
                Row(
                    Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    PreviewCard(
                        service, state, running, showLiveSurface, fullScreen,
                        height = null, compact = true,
                        modifier = Modifier.weight(1.25f).fillMaxHeight(),
                    )
                    Column(
                        Modifier.weight(0.9f).fillMaxHeight().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CompactHeader(running, carPlusAvailable)
                        Text(
                            "${state.width}×${state.height} · ${state.fps} FPS · H.264",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                        )
                        PrimaryAction(running, carPlusAvailable, compact = true, onClick = startOrStop)
                        OutputCard(state, showOutput, compact = true, connectionLines = 1)
                        if (state.model.directTcp && showHintInWide) BluetoothHint()
                    }
                }
            } else {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(if (compactWidth || tightHeight) 12.dp else 16.dp),
                ) {
                    HomeHeader(running, carPlusAvailable, compactWidth)
                    PreviewCard(
                        service, state, running, showLiveSurface, fullScreen,
                        height = when {
                            compactWidth -> 160.dp
                            tightHeight -> 180.dp
                            else -> 220.dp
                        },
                        compact = compactWidth,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MetricsRow(state)
                    PrimaryAction(running, carPlusAvailable, compact = compactWidth, onClick = startOrStop)
                    OutputCard(state, showOutput, compact = compactWidth)
                    if (state.model.directTcp && !tightHeight) BluetoothHint()
                }
            }
        }
    }

    @Composable
    private fun HomeHeader(running: Boolean, carPlusAvailable: Boolean, compact: Boolean) {
        val colors = MaterialTheme.colorScheme
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(if (compact) 40.dp else 44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.primary.copy(alpha = 0.10f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(ImageVector.vectorResource(R.drawable.ic_output_screen), null, tint = colors.primary,
                    modifier = Modifier.size(if (compact) 21.dp else 23.dp))
            }
            Column(Modifier.weight(1f)) {
                Text("ZXMOTO 820",
                    style = if (compact) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold, color = colors.onBackground)
                Text("CarLife · 手机互联投屏", style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant)
            }
            StatusPill(
                when {
                    running -> "Car+ 运行中"
                    carPlusAvailable -> "准备就绪"
                    else -> "缺少 Car+"
                },
                active = running || carPlusAvailable,
            )
        }
    }

    @Composable
    private fun CompactHeader(running: Boolean, carPlusAvailable: Boolean) {
        val colors = MaterialTheme.colorScheme
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text("ZXMOTO 820", style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold, color = colors.onBackground)
                Text(if (running) "Car+ 正在投送" else "CarLife · 手机互联投屏",
                    style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
            StatusPill(
                when {
                    running -> "运行中"
                    carPlusAvailable -> "就绪"
                    else -> "缺少 Car+"
                },
                active = running || carPlusAvailable,
            )
        }
    }

    @Composable
    private fun PreviewCard(
        service: ProjectionService,
        state: ProjectionState,
        running: Boolean,
        showLiveSurface: Boolean,
        fullScreen: () -> Unit,
        height: Dp?,
        compact: Boolean,
        modifier: Modifier = Modifier,
    ) {
        val colors = MaterialTheme.colorScheme
        Surface(
            shape = RoundedCornerShape(if (compact) 20.dp else 24.dp),
            color = colors.surfaceContainerLow,
            modifier = modifier,
        ) {
            Column(Modifier.padding(if (compact) 10.dp else 12.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).background(if (running) colors.primary else colors.onSurfaceVariant, CircleShape))
                    Spacer(Modifier.width(8.dp))
                    Text(if (running) "Car+ 画面" else "Car+ 未连接",
                        style = MaterialTheme.typography.titleSmall,
                        color = if (running) colors.onSurface else colors.onSurfaceVariant)
                    Spacer(Modifier.weight(1f))
                    if (running) TextButton(
                        onClick = fullScreen,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    ) { Text("全屏", style = MaterialTheme.typography.labelMedium) }
                }
                Box(
                    Modifier.fillMaxWidth()
                        .then(if (height != null) Modifier.height(height) else Modifier.weight(1f))
                        .clip(RoundedCornerShape(if (compact) 14.dp else 18.dp))
                        .background(UiColor(0xFF04080F)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (running && showLiveSurface) {
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            val ratio = if (state.height > 0) state.width.toFloat() / state.height else 16f / 9f
                            val fittedWidth = min(maxWidth.value, maxHeight.value * ratio)
                            Box(Modifier.align(Alignment.Center).size(fittedWidth.dp, (fittedWidth / ratio).dp)) {
                                AndroidView(modifier = Modifier.fillMaxSize(), factory = { PreviewView(it, service) })
                            }
                        }
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(
                                Modifier.size(if (compact) 38.dp else 44.dp)
                                    .background(colors.primary.copy(alpha = 0.08f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(ImageVector.vectorResource(R.drawable.ic_output_screen), null,
                                    tint = colors.primary.copy(alpha = 0.75f),
                                    modifier = Modifier.size(if (compact) 20.dp else 22.dp))
                            }
                            Text(if (running) "等待 Car+ 画面" else "启动后在此预览",
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                    }
                }
                if (!compact && height != null) {
                    Text(state.source, style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }

    @Composable
    private fun MetricsRow(state: ProjectionState) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricChip("画布", "${state.width}×${state.height}", Modifier.weight(1f))
            MetricChip("帧率", "${state.fps} FPS", Modifier.weight(1f))
            MetricChip("编码", "H.264", Modifier.weight(1f))
        }
    }

    @Composable
    private fun MetricChip(label: String, value: String, modifier: Modifier = Modifier) {
        val colors = MaterialTheme.colorScheme
        Surface(modifier, shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerLow) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold, color = colors.onSurface, maxLines = 1)
            }
        }
    }

    @Composable
    private fun PrimaryAction(running: Boolean, carPlusAvailable: Boolean, compact: Boolean, onClick: () -> Unit) {
        val colors = MaterialTheme.colorScheme
        Button(
            onClick = onClick,
            enabled = running || carPlusAvailable,
            modifier = Modifier.fillMaxWidth().heightIn(min = if (compact) 50.dp else 54.dp),
            shape = RoundedCornerShape(if (compact) 16.dp else 18.dp),
            colors = if (running) ButtonDefaults.buttonColors(
                containerColor = colors.errorContainer,
                contentColor = colors.onErrorContainer,
            ) else ButtonDefaults.buttonColors(
                containerColor = colors.primary,
                contentColor = colors.onPrimary,
            ),
        ) {
            Icon(if (running) ImageVector.vectorResource(R.drawable.ic_stop_screen)
                else Icons.Outlined.PlayArrow, null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (running) "停止 CarLife" else "启动并投送 CarLife",
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }
    }

    @Composable
    private fun OutputCard(
        state: ProjectionState,
        showOutput: () -> Unit,
        compact: Boolean,
        connectionLines: Int = 2,
    ) {
        val colors = MaterialTheme.colorScheme
        Surface(
            shape = RoundedCornerShape(if (compact) 16.dp else 20.dp),
            color = colors.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth().clickable { showOutput() },
        ) {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = if (compact) 10.dp else 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    Modifier.size(if (compact) 32.dp else 36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.primary.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(ImageVector.vectorResource(R.drawable.ic_output_screen), null,
                        tint = colors.primary, modifier = Modifier.size(if (compact) 17.dp else 19.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("当前输出", style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant)
                    Text(state.model.title, style = MaterialTheme.typography.bodyLarge,
                        color = colors.onSurface)
                    Text(state.connection, style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant, maxLines = connectionLines,
                        overflow = TextOverflow.Ellipsis)
                }
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null,
                    tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
        }
    }

    @Composable
    private fun BluetoothHint() {
        val colors = MaterialTheme.colorScheme
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Car+ 停在启动页时，可在全屏预览里点掉弹窗；或连接车机蓝牙。",
                modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant)
            TextButton(onClick = { open("", android.provider.Settings.ACTION_BLUETOOTH_SETTINGS) },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                Text("蓝牙设置", style = MaterialTheme.typography.labelMedium)
            }
        }
    }

    @Composable
    private fun StatusPill(text: String, active: Boolean) {
        val colors = MaterialTheme.colorScheme
        Surface(
            color = if (active) colors.primary.copy(alpha = 0.10f) else colors.surfaceContainerHigh,
            shape = RoundedCornerShape(50),
        ) {
            Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).background(if (active) colors.primary else colors.onSurfaceVariant, CircleShape))
                Text(text, style = MaterialTheme.typography.labelSmall,
                    color = if (active) colors.primary else colors.onSurfaceVariant)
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
        Group("输出设置") {
            ModelSelector(service, state)
            Rule()
            Setting(Icons.Outlined.Build, Gray, "显示区域", enabled = !state.outputRunning) { editingArea = true }
            Rule()
            Setting(
                if (state.connected) Icons.Outlined.CheckCircle else Icons.Outlined.Search,
                if (state.connected) Green else Blue,
                "连接状态",
                detail = state.connection,
                chevron = false,
            )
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
                            .setCaptureActivity(QrScanActivity::class.java)
                            .setPrompt("扫描车机屏幕上的二维码（双指缩放）")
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
                    Text("3. 系统设置 → 应用 → 自启动 → 允许 ZXMOTO 820；")
                    Text("4. 最近任务里锁定 ZXMOTO 820 卡片。")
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
                    Text("打开最近任务（底部上滑或方块键），找到 ZXMOTO 820 卡片：")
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
            appendLine("ZXMOTO 820 " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")")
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
            putExtra(Intent.EXTRA_SUBJECT, "ZXMOTO 820 日志")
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


private val Blue = UiColor(0xFF9CC7FF)
private val Indigo = UiColor(0xFFC4B5FD)
private val Orange = UiColor(0xFFFFD28A)
private val Red = UiColor(0xFFFFA8A8)
private val Purple = UiColor(0xFFE0B6FF)
private val Green = UiColor(0xFF9BE7C4)
private val Gray = UiColor(0xFFA6B3C4)

@Composable
internal fun Group(
    title: String? = null,
    titleStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.labelLarge,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title != null) Text(title, Modifier.padding(horizontal = 4.dp),
            style = titleStyle, color = colors.onSurfaceVariant)
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
private fun Rule() = HorizontalDivider(
    Modifier.padding(start = 66.dp, end = 16.dp),
    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
)

@Composable
private fun Setting(
    icon: ImageVector, accent: UiColor, label: String, detail: String? = null,
    enabled: Boolean = true, external: Boolean = false, trailing: (@Composable () -> Unit)? = null,
    selector: Boolean = false, chevron: Boolean = true, onClick: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val action = if (onClick == null) Modifier else Modifier.clickable(enabled = enabled, onClick = onClick)
    val trailingContent: (@Composable () -> Unit)? = when {
        trailing != null -> trailing
        onClick != null && enabled && chevron -> {
            {
                Icon(
                    when {
                        external -> ImageVector.vectorResource(R.drawable.ic_external_link)
                        selector -> Icons.Outlined.KeyboardArrowDown
                        else -> Icons.AutoMirrored.Outlined.KeyboardArrowRight
                    },
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        else -> null
    }
    ListItem(
        modifier = Modifier.fillMaxWidth().then(action),
        colors = ListItemDefaults.colors(containerColor = UiColor.Transparent),
        leadingContent = {
            Box(
                Modifier.size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = if (enabled) accent else colors.onSurfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.size(18.dp),
                )
            }
        },
        headlineContent = {
            Text(label, fontWeight = FontWeight.Medium,
                color = if (enabled) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.65f))
        },
        supportingContent = if (detail != null) {
            { Text(detail, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        } else null,
        trailingContent = trailingContent,
    )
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

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        // 旋转/尺寸变化后重新确认预览 Surface，并请求关键帧，避免黑屏不恢复。
        if (holder.surface.isValid) service.attachPreview(holder.surface)
    }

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
