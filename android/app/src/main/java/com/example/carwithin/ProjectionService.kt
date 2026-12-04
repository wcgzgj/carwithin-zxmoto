package com.example.carwithin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.PowerManager
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.p2p.WifiP2pDevice
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import com.example.carwithin.vendor.carlife.CarLifeLink
import com.example.carwithin.vendor.media.H264Decoder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.Executors

internal data class ProjectionState(
    val source: String = "CarLife 未连接",
    val connection: String = "仪表未连接",
    val output: String = "投屏未开始",
    val peers: List<WifiP2pDevice> = emptyList(),
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val carLifeRunning: Boolean = false,
    val width: Int = InstrumentOutput.WIDTH,
    val height: Int = InstrumentOutput.HEIGHT,
    val outputRunning: Boolean = false,
    val testPattern: Boolean = false,
    val fps: Int = 20,
    val zxmotoFill: Boolean = true,
    val model: InstrumentModel = InstrumentModel.NINEBOT_FIVE,
    val autoConnect: Boolean = false,
    val logs: List<String> = emptyList(),
)

class ProjectionService : Service() {
    internal inner class LocalBinder : Binder() {
        val service get() = this@ProjectionService
    }

    private val main = Handler(Looper.getMainLooper())
    private val receiver = Executors.newSingleThreadExecutor()
    private val sender = Executors.newSingleThreadExecutor()
    private val mutableState = MutableStateFlow(ProjectionState())
    internal val state = mutableState.asStateFlow()
    private val preview = VideoPreview()
    private val wifiJoiner by lazy { WifiJoiner(this) }
    private var previewSurface: Surface? = null
    private var previewSuspended = false
    private var activityVisible = true
    private lateinit var p2p: P2pController
    internal lateinit var vehicleBle: NinebotVehicleBle
        private set
    private var route: P2pController.Route? = null
    private var source: CarLifeSession? = null
    private var output: InstrumentOutput? = null
    private var foreground = false
    private var autoOutput = false
    private var needsVehicleNavigation = false
    private var vehicleNavigationReady = false
    private var canReconnectVehicleWifi = false
    private var reportedAddress: String? = null
    private var pendingVehicleTarget: Target? = null
    private var autoConnect = false
    private var autoSession = false
    private var autoPaused = false
    private var lastRecord: String? = null
    private var autoWatch: Runnable? = null
    private var autoStopWork: Runnable? = null
    private var sendWatchdog: Runnable? = null
    private var restartCount = 0
    private var restartWindowStart = 0L
    private var joining = false
    private val wakeLock by lazy {
        (getSystemService(PowerManager::class.java)).newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "CarWithin:session",
        )
    }
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    previewSuspended = true
                    source?.suspendPreview()
                    record("锁屏：暂停预览解码，仪表输出继续")
                }
                Intent.ACTION_SCREEN_ON -> {
                    previewSuspended = false
                    if (activityVisible) source?.resumePreview(previewSurface)
                }
            }
        }
    }
    private val settings by lazy { getSharedPreferences("projection", MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()

        DiagnosticLog.init(this)
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "投屏会话", NotificationManager.IMPORTANCE_LOW))
        notifications.createNotificationChannel(
            NotificationChannel(ALERT_CHANNEL, "连接提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
                enableVibration(false)
            },
        )
        ensureLiveShortcut()
        val savedModel = InstrumentModel.entries.find { it.name == settings.getString("model", null) }
        autoConnect = settings.getBoolean("auto_connect", false)
        mutableState.update {
            it.copy(fps = settings.getInt("fps", 20).takeIf { fps -> fps in listOf(20, 25, 30) } ?: 20,
                zxmotoFill = settings.getBoolean("zxmoto_fill", true),
                model = savedModel ?: it.model,
                autoConnect = autoConnect)
        }
        vehicleBle = NinebotVehicleBle(this, ::record, ::vehicleNavigationChanged)
        p2p = P2pController(this, object : P2pController.Listener {
            override fun log(message: String) = record(message)
            override fun peers(peers: List<WifiP2pDevice>) = mutableState.update { it.copy(peers = peers) }
            override fun route(next: P2pController.Route?) {
                if (next != route) stopOutput()
                route = next
                mutableState.update { it.copy(
                    connected = next != null,
                    connecting = false,
                    connection = next?.let { "已连接 " + it.target().name() } ?: it.connection,
                    output = if (next == null && autoOutput) "等待连接仪表" else it.output,
                ) }
                updateWakeLock()
                refreshNotification()
                if (next == null && source != null) notifyDisconnected()
                if (next != null) {
                    cancelAutoStop()
                    val key = state.value.model.name
                    settings.edit().putString("target_name_" + key, next.target().name())
                        .putString("target_mac_" + key, next.target().mac()).apply()
                    if (needsVehicleNavigation && vehicleNavigationReady && pendingVehicleTarget == next.target()) {
                        bindVehicleTarget(next.target())
                    }
                    pendingVehicleTarget = null
                    if (autoOutput) startOutput(false)
                    // 记忆自动连接：识别到记住的仪表后自动开启 CarLife。
                    if (autoConnect && !autoPaused && source == null) {
                        autoSession = true
                        record("自动连接：已找到记住的仪表 " + next.target().name() + "，正在启动 CarLife")
                        startCarLife(withInstrument = true, canReconnect = true)
                        openCarPlus()
                    }
                } else if (source != null) {
                    scheduleAutoStop()
                }
            }
            override fun connectionStatus(message: String, connecting: Boolean) {
                mutableState.update { it.copy(connection = message, connecting = connecting) }
                updateWakeLock()
                refreshNotification()
            }
        })
        if (state.value.model.directTcp) refreshInstrumentConnection()
        if (autoConnect) {
            keepRunning()
            scheduleAutoWatch()
        }
        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, screenFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, screenFilter)
        }
        updateWakeLock()
    }

    override fun onBind(intent: Intent): IBinder {
        autoPaused = false
        scheduleAutoWatch()
        return LocalBinder()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopOutput()
            stopCarLife()
        }
        return START_STICKY
    }

    internal fun scan() = p2p.scan()

    internal fun selectModel(model: InstrumentModel) {
        if (state.value.connecting || route != null || needsVehicleNavigation) return
        mutableState.update { it.copy(model = model) }
        settings.edit().putString("model", model.name).apply()
        if (model.directTcp) refreshInstrumentConnection()
        else mutableState.update { it.copy(connected = false) }
    }

    internal fun connect(device: WifiP2pDevice) {
        if (!state.value.model.matches(device.deviceName)) return
        runCatching { Target(device.deviceName.orEmpty(), device.deviceAddress.orEmpty()) }
            .onSuccess {
                if (needsVehicleNavigation && vehicleNavigationReady) pendingVehicleTarget = it
                p2p.connect(it, false, if (state.value.model.directTcp) 2 else 0)
            }
            .onFailure { record("设备缺少完整名称或地址") }
    }

    internal fun disconnect() = p2p.disconnect()

    /** 优先用 App 自己申请加入的仪表热点；其次任意已连接的 Wi-Fi。 */
    private fun wifiNetwork(): Network? {
        wifiJoiner.network?.let { return it }
        val manager = getSystemService(ConnectivityManager::class.java) ?: return null
        return manager.allNetworks.firstOrNull { network ->
            manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    private fun gatewayOf(network: Network): Inet4Address? {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return null
        val link = manager.getLinkProperties(network) ?: return null
        (link.routes.firstOrNull { it.isDefaultRoute }?.gateway as? Inet4Address)?.let { return it }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            (link.dhcpServerAddress as? Inet4Address)?.let { return it }
        }
        return null
    }

    private fun wifiGateway(): Inet4Address? = wifiNetwork()?.let(::gatewayOf)

    internal fun hotspotJoined(): Boolean = wifiJoiner.joined

    internal fun hotspotSsid(): String = settings.getString("zxmoto_ssid", null)?.trim().orEmpty()

    internal fun hotspotPassword(): String = settings.getString("zxmoto_pwd", null).orEmpty()

    /** 保存并申请加入仪表热点；密码只写在本机应用私有存储。 */
    internal fun connectHotspot(ssid: String, password: String) {
        val name = ssid.trim()
        if (name.isEmpty()) {
            record("请填写仪表热点名称")
            return
        }
        settings.edit().putString("zxmoto_ssid", name).putString("zxmoto_pwd", password).apply()
        joining = true
        updateWakeLock()
        main.postDelayed({ if (joining) { joining = false; updateWakeLock() } }, 60_000)
        wifiJoiner.join(name, password) { message ->
            record(message)
            joining = false
            updateWakeLock()
            refreshInstrumentConnection()
        }
    }

    /** 导入车机二维码：保存热点/地址/设备名/key；能连热点时直接申请接入。 */
    internal fun importInstrumentQr(qr: InstrumentQr) {
        val editor = settings.edit()
        qr.ssid?.let { editor.putString("zxmoto_ssid", it) }
        qr.password?.let { editor.putString("zxmoto_pwd", it) }
        qr.address?.let { editor.putString("zxmoto_ip", it) }
        qr.name?.let { editor.putString("zxmoto_p2p_name", it) }
        qr.key?.let { editor.putString("zxmoto_key", it) }
        editor.apply()
        record(
            "已导入二维码：" + listOfNotNull(
                qr.ssid?.let { "热点 $it" },
                qr.address?.let { "地址 $it" },
                qr.name?.let { "设备 $it" },
                qr.password?.let { "密码已保存" },
                qr.key?.let { "key 已保存" },
            ).joinToString("，")
        )
        refreshInstrumentConnection()
        if (qr.ssid != null && qr.password != null) connectHotspot(qr.ssid, qr.password)
    }

    internal fun instrumentQrName(): String =
        settings.getString("zxmoto_p2p_name", null)?.trim().orEmpty()

    internal fun leaveHotspot() {
        wifiJoiner.release()
        record("已释放仪表热点请求")
        refreshInstrumentConnection()
    }

    /** 手动填写的地址优先；留空就用当前 Wi-Fi 网关（仪表热点里网关就是仪表）。 */
    internal fun resolveInstrumentAddress(): Inet4Address? {
        val text = settings.getString("zxmoto_ip", null)?.trim().orEmpty()
        if (text.isNotEmpty()) {
            val manual = runCatching { InetAddress.getByName(text) as? Inet4Address }.getOrNull()
            if (manual != null && !manual.isLoopbackAddress) return manual
        }
        // 只有在应用内加入过仪表热点时才自动取网关，避免误用家里 Wi-Fi 的网关。
        return wifiJoiner.network?.let(::gatewayOf)
    }

    internal fun useCurrentWifiGateway() {
        val gateway = wifiGateway()?.hostAddress
        if (gateway == null) {
            record("当前 Wi-Fi 没有可用网关")
            return
        }
        saveInstrumentAddress(gateway)
        record("已把当前 Wi-Fi 网关 $gateway 存为备用仪表地址")
    }

    internal fun instrumentAddress(): String =
        settings.getString("zxmoto_ip", null)?.trim()?.takeIf { it.isNotEmpty() }
            ?: resolveInstrumentAddress()?.hostAddress
            ?: "未找到"

    internal fun saveInstrumentAddress(text: String) {
        settings.edit().putString("zxmoto_ip", text.trim()).apply()
        refreshInstrumentConnection()
    }

    private fun refreshInstrumentConnection() {
        if (!state.value.model.directTcp) return
        val peer = route?.target()?.name()
        val fallback = resolveInstrumentAddress()?.hostAddress
        val text = peer ?: fallback
        if (text != reportedAddress) {
            reportedAddress = text
            record(
                when {
                    peer != null -> "张雪仪表已通过 Wi-Fi Direct 连接：$peer"
                    fallback != null -> "张雪备用地址：$fallback"
                    else -> "张雪仪表未连接：请在输出设置里扫描仪表，或填写备用地址"
                }
            )
        }
        mutableState.update {
            it.copy(
                connected = peer != null || fallback != null,
                connection = when {
                    peer != null -> "已连接 $peer"
                    fallback != null -> "备用地址 $fallback"
                    else -> "未连接：请扫描仪表"
                },
            )
        }
    }

    private fun vehicleTargetKey(): String? = vehicleBle.state.value.saved?.let {
        "vehicle_route_${it.address}_${state.value.model.name}"
    }

    private fun pairedVehicleTarget(): Target? {
        val key = vehicleTargetKey() ?: return null
        val name = settings.getString(key + "_name", null) ?: return null
        val mac = settings.getString(key + "_mac", null) ?: return null
        return runCatching { Target(name, mac) }.getOrNull()
    }

    internal fun bindConnectedVehicleTarget() {
        val active = route?.target() ?: return
        if (!state.value.model.supportsVehicleBle || source != null) return
        bindVehicleTarget(active)
        record("已为当前车辆保存仪表 ${active.name()}")
    }

    private fun bindVehicleTarget(target: Target) {
        val key = vehicleTargetKey() ?: return
        settings.edit().putString(key + "_name", target.name()).putString(key + "_mac", target.mac()).apply()
    }

    internal fun selectFps(fps: Int) {
        if (source != null || output != null || fps !in listOf(20, 25, 30)) return
        mutableState.update { it.copy(fps = fps) }
        settings.edit().putInt("fps", fps).apply()
    }

    internal fun selectFill(fill: Boolean) {
        if (source != null || output != null) return
        mutableState.update { it.copy(zxmotoFill = fill) }
        settings.edit().putBoolean("zxmoto_fill", fill).apply()
    }

    internal fun displayArea(model: InstrumentModel) =
        OutputDisplayArea.decode(settings.getString("output_area_${model.name}", null))
            .bounded(model.profile.width(), model.profile.height())

    internal fun saveDisplayArea(model: InstrumentModel, area: OutputDisplayArea) {
        if (output != null || state.value.model != model) return
        val bounded = area.bounded(model.profile.width(), model.profile.height())
        settings.edit().putString("output_area_${model.name}", bounded.encode()).apply()
    }

    internal fun setAutoConnect(enabled: Boolean) {
        autoConnect = enabled
        settings.edit().putBoolean("auto_connect", enabled).apply()
        mutableState.update { it.copy(autoConnect = enabled) }
        record(
            if (enabled) "已开启记忆自动连接：识别到记住的仪表后自动启动 CarLife，离开 3 分钟后自动停止"
            else "已关闭记忆自动连接"
        )
        if (enabled) {
            keepRunning()
            scheduleAutoWatch()
        } else {
            stopAutoWatch()
            cancelAutoStop()
            releaseForegroundIfIdle()
        }
    }

    private fun savedTargetFor(model: InstrumentModel): Target? {
        val name = settings.getString("target_name_" + model.name, null) ?: return null
        val mac = settings.getString("target_mac_" + model.name, null) ?: return null
        if (!model.matches(name)) return null
        return runCatching { Target(name, mac) }.getOrNull()
    }

    private fun hasWifiPermission(): Boolean {
        val permission = if (android.os.Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
        else Manifest.permission.ACCESS_FINE_LOCATION
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    /** 记住的仪表周期性重连：没连上时每 20 秒尝试一次，连上后由 route 回调接管。 */
    private fun scheduleAutoWatch() {
        if (!autoConnect || autoWatch != null) return
        val task = Runnable {
            if (!autoConnect || autoPaused) return@Runnable
            if (route == null && !state.value.connecting) {
                val target = savedTargetFor(state.value.model)
                if (target == null) {
                    if (lastRecord != "自动连接：还没有记住的仪表") {
                        record("自动连接：还没有记住的仪表")
                    }
                } else if (hasWifiPermission()) {
                    p2p.connect(target, true)
                } else if (lastRecord != "自动连接：缺少附近 Wi-Fi 权限") {
                    record("自动连接：缺少附近 Wi-Fi 权限，请在系统设置中授予")
                }
            }
            autoWatch?.let { main.postDelayed(it, AUTO_WATCH_MS) }
        }
        autoWatch = task
        main.postDelayed(task, AUTO_WATCH_MS)
    }

    private fun stopAutoWatch() {
        autoWatch?.let { main.removeCallbacks(it) }
        autoWatch = null
    }

    /** 离开仪表信号后给 3 分钟：期间重新连上会取消，仍未连上则停止 CarLife。 */
    private fun scheduleAutoStop() {
        if (!autoConnect) return
        cancelAutoStop()
        record("仪表连接已断开，3 分钟内未恢复将自动停止 CarLife")
        val work = Runnable {
            autoStopWork = null
            if (autoConnect && source != null) {
                record("已离开仪表 3 分钟，自动停止 CarLife")
                stopCarLife()
            }
        }
        autoStopWork = work
        main.postDelayed(work, AUTO_STOP_MS)
    }

    private fun cancelAutoStop() {
        autoStopWork?.let { main.removeCallbacks(it) }
        autoStopWork = null
    }

    private fun openCarPlus() {
        val packageName = "com.oplus.ocar"
        val direct = Intent().setComponent(ComponentName(packageName, "$packageName.CarlifeActivity"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { startActivity(direct) }.isSuccess) return
        val menu = packageManager.getLaunchIntentForPackage(packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (menu == null || runCatching { startActivity(menu) }.isFailure) {
            record("自动连接：无法自动打开 Car+，请手动打开")
        }
    }

    internal fun startCarLife(withInstrument: Boolean = false, canReconnect: Boolean = false) {
        if (source != null) return
        if (state.value.testPattern) stopOutput()
        keepRunning()
        val canvasModel = state.value.model
        // CarLife 实际只支持 848×480，请求其它尺寸会被回退，这里直接用它的实际尺寸。
        val canvasWidth = if (canvasModel == InstrumentModel.ZXMOTO_500) 800 else InstrumentOutput.WIDTH
        val canvasHeight = if (canvasModel == InstrumentModel.ZXMOTO_500) 400 else 480
        val session = CarLifeSession(state.value.fps, canvasWidth, canvasHeight)
        source = session
        autoOutput = withInstrument
        needsVehicleNavigation = withInstrument && state.value.model.supportsVehicleBle && vehicleBle.state.value.saved != null
        vehicleNavigationReady = false
        canReconnectVehicleWifi = canReconnect
        pendingVehicleTarget = null
        session.attach(previewSurface)
        mutableState.update { it.copy(carLifeRunning = true, source = "等待 Car+ 的本机 CarLife 连接") }
        updateWakeLock()
        refreshNotification()
        receiver.execute { session.link.connect(45_000) }
        if (needsVehicleNavigation) {
            if (vehicleBle.startNavigation()) mutableState.update { it.copy(output = "正在通过蓝牙唤醒九号仪表…") }
            else mutableState.update { it.copy(output = vehicleBle.state.value.status) }
        } else if (autoOutput) prepareInstrument(canReconnect)
        main.postDelayed({
            if (source === session && !session.hasPicture) {
                receiver.execute { session.link.requestKeyframe() }
            }
        }, 50_000)
        main.postDelayed({
            if (source === session && !session.hasPicture) {
                finishSource(session, "等待 CarLife 首帧超时，请检查 Car+ 版本和车联界面")
            }
        }, 75_000)
    }

    private fun vehicleNavigationChanged(ready: Boolean, message: String) {
        if (!needsVehicleNavigation || !autoOutput || source == null) return
        vehicleNavigationReady = ready
        if (ready) {
            prepareInstrument(canReconnectVehicleWifi)
        } else {
            stopOutput(message)
            mutableState.update { it.copy(output = message) }
        }
    }

    private fun prepareInstrument(canReconnect: Boolean) {
        if (state.value.model.directTcp) {
            if (route == null && resolveInstrumentAddress() == null) {
                mutableState.update { it.copy(output = "请先在输出设置里扫描并连接张雪仪表") }
                record("CarLife 自动输出 · 张雪仪表未连接")
                return
            }
            refreshInstrumentConnection()
            startOutput(false)
            return
        }
        val vehicleTarget = if (needsVehicleNavigation) pairedVehicleTarget() else null
        if (route != null && (!needsVehicleNavigation || route?.target() == vehicleTarget)) {
            startOutput(false)
            return
        }
        val model = state.value.model
        val key = model.name
        val name = settings.getString("target_name_" + key, null)
        val mac = settings.getString("target_mac_" + key, null)
        val target = if (needsVehicleNavigation) vehicleTarget
        else if (name != null && mac != null && model.matches(name)) {
            runCatching { Target(name, mac) }.getOrNull()
        } else null
        val message = when {
            needsVehicleNavigation && route != null -> "当前 Wi-Fi 仪表未与此车辆关联，请断开后重新选择仪表"
            state.value.connecting -> "等待连接仪表"
            target == null && needsVehicleNavigation -> "导航已开启，请扫描并选择这辆车的 Wi-Fi 仪表"
            target == null -> "请在当前输出中选择仪表"
            !canReconnect -> "请在当前输出中授权并连接仪表"
            else -> "正在重连上次的仪表"
        }
        mutableState.update { it.copy(output = message) }
        record("CarLife 自动输出 · " + message)
        if (route == null && target != null && canReconnect && !state.value.connecting) p2p.connect(target, true)
    }

    internal fun stopCarLife() {
        source?.let { finishSource(it, "CarLife 已停止") }
    }

    private fun finishSource(session: CarLifeSession, message: String) {
        if (source !== session) return
        source = null
        autoOutput = false
        endVehicleNavigation()
        if (!state.value.testPattern) {
            stopOutput()
            mutableState.update { it.copy(output = "投屏已停止") }
        }
        session.close()
        autoSession = false
        cancelAutoStop()
        mutableState.update { it.copy(carLifeRunning = false, source = message) }
        record(message)
        scheduleAutoWatch()
        updateWakeLock()
        refreshNotification()
        releaseForegroundIfIdle()
    }

    internal fun startOutput(testPattern: Boolean) {
        val model = state.value.model
        // P2P 直连时优先用车机组播地址和 P2P 网络；保存的 IP / 热点网络只作兜底。
        val direct = if (model.directTcp) route?.remote() ?: resolveInstrumentAddress() else null
        val directNetwork = if (model.directTcp) route?.network() ?: wifiNetwork() else null
        if (model.directTcp && direct == null && route == null) {
            record("张雪仪表未连接：请先扫描并连接仪表，或填写备用地址")
            return
        }
        if (!model.directTcp) {
            val target = route ?: return
            if (needsVehicleNavigation && (!vehicleNavigationReady || target.target() != pairedVehicleTarget())) return
        }
        if ((!testPattern && source == null) || output != null) return
        keepRunning()
        lateinit var session: InstrumentOutput
        val settings = state.value
        val base = model.profile
        val profile = when {
            model == InstrumentModel.NINEBOT_FIVE -> StreamProfile(base.width(), base.height(), settings.fps,
                base.bitrate(), 0, StreamProfile.Scale.FIT)
            model == InstrumentModel.ZXMOTO -> StreamProfile(base.width(), base.height(), base.fps(),
                base.bitrate(), base.rotation(),
                if (settings.zxmotoFill) StreamProfile.Scale.STRETCH else StreamProfile.Scale.FIT,
                base.codec(), base.jpegQuality(), base.transport())
            else -> base
        }
        // CarLife 的实际帧率由 VIDEO_INIT_DONE 协商；投送可能早于 CarLife 握手完成，
        // 因此等待最多 1.5 秒取实际值，取不到才回退到用户请求值，避免按 30fps 重复编码 20fps 源。
        val requestedFps = settings.fps
        val sourceFps = java.util.function.IntSupplier {
            var actual = source?.link?.canvasFps ?: 0
            val deadline = SystemClock.elapsedRealtime() + 1_500
            while (actual <= 0 && source != null && SystemClock.elapsedRealtime() < deadline) {
                try {
                    Thread.sleep(50)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
                actual = source?.link?.canvasFps ?: 0
            }
            if (actual > 0) actual else requestedFps
        }
        var failed: String? = null
        session = InstrumentOutput(
            this, route, direct, directNetwork,
            profile, if (testPattern) null else preview, displayArea(model),
            when {
                model == InstrumentModel.ZXMOTO -> InstrumentOutput.WIDTH
                model == InstrumentModel.ZXMOTO_500 -> 800
                else -> settings.width
            },
            if (model.directTcp) (if (model == InstrumentModel.ZXMOTO_500) 400 else 480) else settings.height,
            sourceFps,
            // 820 单解码硬解已在实车验证；默认走硬解，初始化/运行中失败自动回退软解。
            hardwareInput = model == InstrumentModel.ZXMOTO && !testPattern && source != null,
            onHardwareSurface = { surface -> source?.attachHardwareSink(surface) ?: false },
            onHardwareFallback = { source?.detachHardwareSink() },
            onStatus = { status ->
                main.post {
                    if (output === session) {
                        mutableState.update { it.copy(output = status) }
                        refreshNotification()
                    }
                }
            },
            onLog = { message ->
                main.post {
                    if (output === session) {
                        if (message.contains("失败")) failed = message
                        record(message)
                    }
                }
            },
            onFinished = { reason ->
                main.post {
                    if (output === session) {
                        stopOutput(reason ?: failed ?: "仪表投屏会话已结束")
                        if (needsVehicleNavigation) {
                            autoOutput = false
                            endVehicleNavigation()
                        }
                    }
                }
            },
        )
        output = session
        if (!testPattern) source?.enableInstrument(true)
        mutableState.update { it.copy(
            outputRunning = true,
            testPattern = testPattern,
            output = when {
                model == InstrumentModel.NINEBOT_JPEG -> "等待九号 4.3 寸仪表回应…"
                testPattern -> "正在发送动态测试图"
                else -> "等待 CarLife 画面"
            },
        ) }
        sender.execute {
            runCatching { session.run() }.onFailure {
                record("投屏会话异常：" + it.javaClass.simpleName + " / " + it.message)
            }
        }
        startSendWatchdog()
        updateWakeLock()
        refreshNotification()
    }

    /** 投屏 8 秒没有发出新帧时自动重建会话，避免车机停在最后一帧。 */
    private fun startSendWatchdog() {
        stopSendWatchdog()
        val task = object : Runnable {
            override fun run() {
                val current = output
                if (current == null || !state.value.outputRunning) {
                    main.postDelayed(this, 5_000)
                    return
                }
                val now = SystemClock.elapsedRealtime()
                val last = current.lastSendAt()
                val ready = current.readyAt()
                val sourceReady = state.value.testPattern || source?.hasPicture == true
                val noFirstFrame = last == 0L && ready > 0 && sourceReady && now - ready > 10_000
                if ((last > 0 && now - last > 8_000) || noFirstFrame) {
                    val within = now - restartWindowStart < 300_000
                    if (!within) {
                        restartWindowStart = now
                        restartCount = 0
                    }
                    restartCount++
                    val stalled = if (last > 0) "${(now - last) / 1000} 秒没有发出新帧"
                    else "协商成功后 ${(now - ready) / 1000} 秒没有发出首帧"
                    record("投屏 $stalled，自动重建会话（第 $restartCount 次）")
                    if (restartCount <= 1) {
                        stopOutput("正在重建投屏会话")
                        main.postDelayed({
                            if (source != null && output == null) startOutput(false)
                        }, 800)
                    } else {
                        record("投屏仍未恢复，请到车机退出并重新进入手机互联页面后再试")
                        stopOutput("投屏未恢复，请重进车机互联页")
                    }
                    return
                }
                main.postDelayed(this, 5_000)
            }
        }
        sendWatchdog = task
        main.postDelayed(task, 5_000)
    }

    private fun stopSendWatchdog() {
        sendWatchdog?.let { main.removeCallbacks(it) }
        sendWatchdog = null
    }

    internal fun pauseOutput() {
        autoOutput = false
        endVehicleNavigation()
        stopOutput()
    }

    private fun endVehicleNavigation() {
        if (needsVehicleNavigation) vehicleBle.stopNavigation()
        needsVehicleNavigation = false
        vehicleNavigationReady = false
        pendingVehicleTarget = null
    }

    private fun stopOutput(message: String = "投屏已停止") {
        val session = output ?: return
        stopSendWatchdog()
        // 先让 CarLife 侧释放硬解 sink / 预览，再停发送会话。
        source?.enableInstrument(false)
        output = null
        session.stop()
        mutableState.update { it.copy(outputRunning = false, testPattern = false, output = message) }
        updateWakeLock()
        refreshNotification()
        releaseForegroundIfIdle()
    }

    internal fun attachPreview(surface: Surface) {
        previewSurface = surface
        source?.let { session ->
            session.attach(surface)
            receiver.execute { session.requestFrame() }
        }
    }

    /** App 不可见时暂停预览解码/绘制，仪表输出继续；回到前台再恢复。 */
    internal fun setActivityVisible(visible: Boolean) {
        activityVisible = visible
        val session = source ?: return
        if (visible && previewAllowed()) session.resumePreview(previewSurface)
        else session.suspendPreview()
    }

    /** 旋转/折叠后请求一个新的关键帧，避免预览解码器等不到 IDR 而黑屏。 */
    internal fun requestPreviewFrame() {
        source?.let { session -> receiver.execute { session.requestFrame() } }
    }

    private fun previewAllowed() = !previewSuspended && activityVisible

    internal fun detachPreview(surface: Surface) {
        if (previewSurface !== surface) return
        previewSurface = null
        source?.attach(null)
    }

    internal fun touch(action: Int, x: Float, y: Float): Boolean {
        val session = source ?: return false
        val width = session.link.canvasWidth
        val height = session.link.canvasHeight
        if (!session.hasPicture || width <= 0 || height <= 0) return false
        return session.link.touch(action, (x * width).toInt(), (y * height).toInt())
    }

    internal fun record(message: String) {
        if (message.isBlank()) return
        android.util.Log.i("CarWithin", message)
        DiagnosticLog.append(message)
        if (message == lastRecord) return
        lastRecord = message
        val stamp = java.time.LocalTime.now().withNano(0).toString()
        mutableState.update { it.copy(logs = (listOf("$stamp $message") + it.logs).take(200)) }
    }

    private fun openIntent(): PendingIntent =
        PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    private fun buildNotification(text: String): Notification {
        val stop = PendingIntent.getService(
            this, 0, Intent(this, ProjectionService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_slideshow)
            .setContentTitle("ZXMOTO 投屏")
            .setContentText(text)
            .setContentIntent(openIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, "停止", stop).build())
        if (android.os.Build.VERSION.SDK_INT >= 36) {
            // Android 16 Live Updates：ColorOS 等系统可把 promoted ongoing 通知展示为实时/流体云卡片。
            val style = Notification.ProgressStyle()
                .setProgressIndeterminate(true)
                .setStyledByProgress(false)
            builder.setStyle(style)
            builder.setRequestPromotedOngoing(true)
            builder.setShortcutId(LIVE_SHORTCUT_ID)
        }
        return builder.build()
    }

    private fun ensureLiveShortcut() {
        runCatching {
            val builder = ShortcutInfo.Builder(this, LIVE_SHORTCUT_ID)
                .setShortLabel("投屏")
                .setLongLabel("张雪 820 投屏")
                .setIcon(Icon.createWithResource(this, R.drawable.ic_output_screen))
                .setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
            if (android.os.Build.VERSION.SDK_INT >= 30) builder.setLongLived(true)
            getSystemService(ShortcutManager::class.java)?.setDynamicShortcuts(listOf(builder.build()))
        }
    }

    private fun keepRunning() {
        if (foreground) return
        startService(Intent(this, ProjectionService::class.java))
        startForeground(1, buildNotification("车联会话运行中"))
        foreground = true
        refreshNotification()
    }

    /** 连接/投屏阶段持有唤醒锁，保证锁屏后握手与编码不被休眠打断。 */
    private fun updateWakeLock() {
        val s = state.value
        val needed = s.connecting || s.carLifeRunning || s.outputRunning || joining
        if (needed) {
            if (!wakeLock.isHeld) {
                runCatching { wakeLock.acquire() }
                    .onSuccess { record("已获取唤醒锁：连接/投屏期间保持 CPU 运行") }
                    .onFailure { record("获取唤醒锁失败：" + it.message) }
            }
        } else if (wakeLock.isHeld) {
            runCatching { wakeLock.release() }
        }
    }

    private fun refreshNotification() {
        if (!foreground) return
        val s = state.value
        val text = when {
            s.outputRunning -> s.output.ifBlank { "正在投屏 · " + s.model.title }
            s.carLifeRunning -> "CarLife 运行中，等待仪表"
            s.connecting -> "正在连接仪表…"
            autoConnect -> "自动连接已开启，等待仪表"
            else -> "车联会话运行中"
        }
        getSystemService(NotificationManager::class.java)?.notify(1, buildNotification(text))
    }

    private fun notifyDisconnected() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val notification = Notification.Builder(this, ALERT_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("仪表连接已断开")
            .setContentText("3 分钟内未恢复将自动停止 CarLife")
            .setAutoCancel(true)
            .setContentIntent(openIntent())
            .build()
        manager.notify(2, notification)
    }

    private fun releaseForegroundIfIdle() {
        if (source == null && output == null && !autoConnect && foreground) {
            foreground = false
            if (wakeLock.isHeld) wakeLock.release()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 从最近任务划掉视为"退出"：先通知车机退出投屏，再按需保留自动连接能力。
        autoPaused = true
        if (output != null || source != null) {
            record("应用从最近任务移除，停止投屏并通知车机")
            pauseOutput()
            stopCarLife()
        }
        refreshNotification()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (wakeLock.isHeld) wakeLock.release()
        runCatching { unregisterReceiver(screenReceiver) }
        output?.stop()
        output = null
        val session = source
        source = null
        session?.close()
        vehicleBle.close()
        wifiJoiner.release()
        p2p.close()
        receiver.shutdownNow()
        sender.shutdown()
        stopAutoWatch()
        cancelAutoStop()
        stopSendWatchdog()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private inner class CarLifeSession(fps: Int, canvasWidth: Int, canvasHeight: Int) : CarLifeLink.Callback, H264Decoder.Listener {
        val link = CarLifeLink(this, canvasWidth, canvasHeight, fps)
        private val surfaceDecoder = SurfaceAvcDecoder(main)
        private var instrumentDecoder: H264Decoder? = null
        private var hardwareSink: SurfaceAvcDecoder? = null
        private var instrumentWaitingForKey = false
        private var sps: ByteArray? = null
        private var pps: ByteArray? = null
        private var received = 0L
        private var lastReceived = 0L
        private var lastRendered = 0L
        private var lastRequested = 0L
        private var width = canvasWidth
        private var height = canvasHeight
        private var lastPts = 0L
        private var lastReport = 0L
        private var lastVideoAt = 0L
        private var lastStallLog = 0L
        private var instrumentErrors = 0
        private var lastInstrumentKeyRequest = 0L
        @Volatile private var closed = false
        private val stallCheck = object : Runnable {
            override fun run() {
                if (closed) return
                val now = SystemClock.elapsedRealtime()
                if (lastVideoAt > 0 && now - lastVideoAt > 10_000 && now - lastStallLog > 30_000) {
                    lastStallLog = now
                    record("CarLife 已 10 秒没有新画面：请检查手机端 Car+ 是否停在弹窗（例如“无法通过车辆播放音频”），可在全屏预览里点掉")
                }
                main.postDelayed(this, 5_000)
            }
        }

        init {
            main.postDelayed(stallCheck, 5_000)
        }
        @Volatile var hasPicture = false
            private set

        override fun onState(message: String) = dispatch {
            mutableState.update { it.copy(source = message) }
            record(message)
        }

        @Synchronized
        override fun onVideoInit(width: Int, height: Int, fps: Int) {
            if (width !in 16..3840 || height !in 16..2160) {
                dispatch { finishSource(this, "收到不支持的 CarLife 画布 " + width + "×" + height) }
                return
            }
            this.width = width
            this.height = height
            dispatch { mutableState.update { it.copy(width = width, height = height) } }
            onState("CarLife 已协商 " + width + "×" + height + " · " + fps + " FPS，等待画面")
        }

        @Synchronized
        override fun onVideoFrame(data: ByteArray, timestampSec: Long) {
            if (closed) return
            try {
                val bytes = Avc.annexBView(data)
                lastVideoAt = SystemClock.elapsedRealtime()
                lastPts = maxOf(lastPts + 1, SystemClock.elapsedRealtimeNanos() / 1000)
                received++
                val key = Avc.hasNal(bytes, 5)
                sps = Avc.parameterSet(bytes, 7) ?: sps
                pps = Avc.parameterSet(bytes, 8) ?: pps
                if (key && sps != null && pps != null && !hasPicture) {
                    hasPicture = true
                    dispatch { record("CarLife 已接收首个完整关键帧") }
                }
                // 单解码器硬解模式下预览由同一个 GL 纹理输出，不再解第二遍。
                if (hardwareSink == null) surfaceDecoder.feed(bytes, key, sps, pps, lastPts, width, height)
                val sink = hardwareSink
                if (sink != null) {
                    val droppedBefore = sink.dropped
                    runCatching { sink.feed(bytes, key, sps, pps, lastPts, width, height) }
                        .onFailure { error ->
                            record("硬解直通解码失败，回退软解：" + error.message)
                            detachHardwareSink()
                        }
                    if (hardwareSink === sink && sink.dropped > droppedBefore &&
                        SystemClock.elapsedRealtime() - lastInstrumentKeyRequest > 3_000) {
                        lastInstrumentKeyRequest = SystemClock.elapsedRealtime()
                        receiver.execute { requestFrame() }
                    }
                }
                if (hardwareSink == null) feedInstrument(bytes, key)
                report()
            } catch (error: Exception) {
                dispatch { finishSource(this, "CarLife 视频格式异常 · " + error.message) }
            }
        }

        override fun onClosed(reason: String) = dispatch { finishSource(this, reason) }
        override fun onDecoderReady(width: Int, height: Int) = Unit
        /**
         * 由 H264Decoder.feed 在 carlife-video 线程同步回调；此时 onVideoFrame 已持有本对象锁。
         * 直接在同一把锁内恢复，避免主线程异步替换解码器与视频线程读取之间的竞态。
         */
        @Synchronized
        override fun onDecoderError(message: String) {
            instrumentErrors++
            record("仪表解码异常（第 $instrumentErrors 次），尝试恢复：" + message)
            instrumentDecoder?.release()
            instrumentDecoder = H264Decoder(this)
            instrumentWaitingForKey = true
            lastInstrumentKeyRequest = 0L
            if (instrumentErrors > 5) {
                instrumentErrors = 0
                dispatch { stopOutput("仪表转码连续失败 · " + message) }
            } else {
                receiver.execute { requestFrame() }
            }
        }

        override fun onBitmap(bitmap: Bitmap) = preview.update(bitmap)
        override fun onFrameRendered(totalFrames: Long, luminance: Int) = Unit

        @Synchronized
        fun attach(surface: Surface?) {
            if (closed) return
            if (hardwareSink != null) {
                // 单解码器：预览 Surface 交给 MirrorSession 的 GL 渲染器；锁屏/后台保持关闭。
                this@ProjectionService.output?.setPreviewSurface(
                    if (this@ProjectionService.previewAllowed()) surface else null
                )
                surfaceDecoder.attach(null)
            } else {
                surfaceDecoder.attach(if (this@ProjectionService.previewAllowed()) surface else null)
            }
        }

        /** 锁屏时停掉预览输出，只保留仪表编码，降低耗电。 */
        @Synchronized
        fun suspendPreview() {
            if (closed) return
            if (hardwareSink != null) this@ProjectionService.output?.setPreviewSurface(null)
            surfaceDecoder.attach(null)
        }

        /** 亮屏后恢复预览；软解路径会在下一个关键帧重建解码器。 */
        @Synchronized
        fun resumePreview(surface: Surface?) {
            if (closed || surface?.isValid != true) return
            if (hardwareSink != null) this@ProjectionService.output?.setPreviewSurface(surface)
            else surfaceDecoder.attach(surface)
            receiver.execute { requestFrame() }
        }

        fun requestFrame() {
            if (!link.isClosed) link.requestKeyframe()
        }

        /** 硬解直通：把编码器输入 Surface 交给第二个硬解实例；失败返回 false 并恢复软解。 */
        @Synchronized
        fun attachHardwareSink(surface: Surface): Boolean {
            if (closed || !surface.isValid) return false
            hardwareSink?.let { return true }
            var sink: SurfaceAvcDecoder? = null
            return try {
                // 单解码器：同一个 sink 同时供编码器和预览使用，帧回调用于预览 FPS 计数。
                sink = SurfaceAvcDecoder(main)
                sink.attach(surface)
                hardwareSink = sink
                lastRendered = 0
                lastReport = SystemClock.elapsedRealtime()
                instrumentDecoder?.release()
                instrumentDecoder = null
                instrumentWaitingForKey = false
                // 停掉预览的第二路 MediaCodec；预览改由 GL 同一纹理输出。
                surfaceDecoder.attach(null)
                this@ProjectionService.output?.setPreviewSurface(
                    if (this@ProjectionService.previewAllowed()) this@ProjectionService.previewSurface else null
                )
                preview.clear()
                record("ZXMOTO 硬解直通：解码器已接到编码器 Surface（单解码 + GL 预览）")
                true
            } catch (error: Exception) {
                runCatching { sink?.closeCodec() }
                hardwareSink = null
                this@ProjectionService.output?.setPreviewSurface(null)
                record("ZXMOTO 硬解直通初始化失败：" + error.message)
                enableInstrument(true)
                false
            }
        }

        @Synchronized
        fun enableInstrument(enabled: Boolean) {
            if (!enabled) {
                // 输出停止：硬解 sink 必须一起关掉；同时把手机预览交还给 surfaceDecoder。
                val sink = hardwareSink
                hardwareSink = null
                runCatching { sink?.closeCodec() }
                val active = this@ProjectionService.output
                active?.disableHardwareInput()
                active?.setPreviewSurface(null)
                lastRendered = 0
                lastReport = SystemClock.elapsedRealtime()
                instrumentDecoder?.release()
                instrumentDecoder = null
                instrumentWaitingForKey = false
                preview.clear()
                // 先摘掉预览解码器；等 GL 线程释放预览窗口后再重新挂上，避免争同一个 Surface。
                surfaceDecoder.attach(null)
                attachPreviewSoon()
                return
            }
            if (hardwareSink != null) {
                instrumentDecoder?.release()
                instrumentDecoder = null
                instrumentWaitingForKey = false
                preview.clear()
                return
            }
            instrumentDecoder?.release()
            instrumentDecoder = H264Decoder(this)
            instrumentWaitingForKey = true
            instrumentErrors = 0
            lastInstrumentKeyRequest = 0L
            preview.clear()
            receiver.execute { requestFrame() }
        }

        /** 硬解失败/停止：关掉 sink，稍后把手机预览交还给 surfaceDecoder。 */
        @Synchronized
        fun detachHardwareSink() {
            val sink = hardwareSink
            hardwareSink = null
            runCatching { sink?.closeCodec() }
            val active = this@ProjectionService.output
            active?.setPreviewSurface(null)
            active?.disableHardwareInput()
            lastRendered = 0
            lastReport = SystemClock.elapsedRealtime()
            instrumentDecoder?.release()
            instrumentDecoder = null
            instrumentWaitingForKey = false
            preview.clear()
            surfaceDecoder.attach(null)
            if (!closed) {
                attachPreviewSoon()
                if (active != null) enableInstrument(true)
            }
        }

        private fun attachPreviewSoon(attempt: Int = 0) {
            main.postDelayed({
                if (closed) return@postDelayed
                val active = this@ProjectionService.output
                if (active?.previewActive() == true && attempt < 20) {
                    attachPreviewSoon(attempt + 1)
                    return@postDelayed
                }
                attach(this@ProjectionService.previewSurface)
            }, 300)
        }

        private fun feedInstrument(bytes: ByteArray, key: Boolean) {
            val decoder = instrumentDecoder ?: return
            var frame = bytes
            if (instrumentWaitingForKey) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastInstrumentKeyRequest > 3_000) {
                    lastInstrumentKeyRequest = now
                    receiver.execute { requestFrame() }
                }
                if (!key) return
                val serial = sps ?: return
                val picture = pps ?: return
                frame = Avc.join(Avc.join(serial, picture), bytes)
                instrumentWaitingForKey = false
                instrumentErrors = 0
            }
            decoder.feed(frame, 0, frame.size, lastPts, width, height)
        }

        private fun report() {
            val now = SystemClock.elapsedRealtime()
            if (lastReport == 0L) {
                lastReport = now
                return
            }
            val duration = now - lastReport
            if (duration < 1000) return
            val rendered = hardwareSink?.framesRendered ?: surfaceDecoder.framesRendered
            val actualWidth = if (hardwareSink != null) width else surfaceDecoder.width.takeIf { it > 0 } ?: width
            val actualHeight = if (hardwareSink != null) height else surfaceDecoder.height.takeIf { it > 0 } ?: height
            val description = String.format(
                java.util.Locale.ROOT,
                "CarLife %d×%d · 接收 %.1f / 预览 %.1f FPS",
                actualWidth, actualHeight,
                (received - lastReceived) * 1000.0 / duration,
                (rendered - lastRendered) * 1000.0 / duration,
            )
            lastReport = now
            lastReceived = received
            lastRendered = rendered
            val dropped = hardwareSink?.dropped ?: surfaceDecoder.dropped
            android.util.Log.i("CarWithinPreview", description + " · 解码输入丢帧 " + dropped)
            dispatch { mutableState.update { it.copy(source = description, width = actualWidth, height = actualHeight) } }
            if (hardwareSink == null && surfaceDecoder.needsKeyFrame && now - lastRequested >= 3000) {
                lastRequested = now
                receiver.execute { requestFrame() }
            }
        }

        private fun dispatch(block: () -> Unit) {
            main.post { if (source === this) block() }
        }

        @Synchronized
        fun close() {
            closed = true
            main.removeCallbacks(stallCheck)
            link.stop()
            surfaceDecoder.closeCodec()
            instrumentDecoder?.release()
            instrumentDecoder = null
            val sink = hardwareSink
            hardwareSink = null
            runCatching { sink?.closeCodec() }
            preview.clear()
        }
    }

    companion object {
        private const val CHANNEL = "projection"
        private const val ALERT_CHANNEL = "projection_alerts"
        private const val LIVE_SHORTCUT_ID = "zxmoto-cast"
        private const val STOP = "com.example.carwithin.STOP_PROJECTION"
        private const val AUTO_WATCH_MS = 20_000L
        private const val AUTO_STOP_MS = 180_000L
    }
}
