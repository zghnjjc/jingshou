package com.jingshu.adguard.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.*
import android.provider.Settings
import android.widget.Toast
import androidx.activity.*
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.*
import androidx.lifecycle.compose.*
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jingshu.adguard.R
import com.jingshu.adguard.data.model.StatType
import com.jingshu.adguard.data.prefs.*
import com.jingshu.adguard.data.seed.DefaultRules
import com.jingshu.adguard.service.*
import com.jingshu.adguard.util.MonotonicClock
import kotlinx.coroutines.*

private val SlateGray = Color(0xFF94A3B8)
private val BrandBlue = Color(0xFF0D6EFD)

class MainActivity : ComponentActivity() {

    private companion object {
        /** 系统开关开着但服务没跑时，先观察这么久再判定为"故障态"。 */
        const val CRASH_CONFIRM_DELAY_MS = 3_000L
    }

    private lateinit var prefs: PrefsManager
    private val serviceCrashed = mutableStateOf(false)
    private val deviceChecks = mutableStateOf(DeviceChecks(false, false, false))
    private var crashSuspectSince = 0L
    private var notificationPermissionPrompted = false
    private var refreshJob: Job? = null
    private var resumeDelayJob: Job? = null
    private var crashConfirmJob: Job? = null
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshStatus() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        prefs = PrefsManager(applicationContext)
        val ruleCount = DefaultRules.DEFAULT_RULE_COUNT
        val onToggleSplash: (Boolean) -> Unit = { enabled -> lifecycleScope.launch { prefs.setSplashSkip(enabled) } }
        val onTogglePopup: (Boolean) -> Unit = { enabled -> lifecycleScope.launch { prefs.setPopupClose(enabled) } }
        val onToggleToast: (Boolean) -> Unit = { enabled -> lifecycleScope.launch { prefs.setShowToast(enabled) } }
        val onOpenBatterySettings: () -> Unit = { launchSettings(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) }
        setContent {
            MaterialTheme {
                val runtimeState by AdGuardAccessibilityService.runtimeState.collectAsStateWithLifecycle()
                val uiState by prefs.uiState.collectAsStateWithLifecycle(initialValue = SettingsUiState())
                LaunchedEffect(runtimeState) { refreshStatus() }
                MainScreen(
                    serviceRunning = runtimeState.isRunning,
                    serviceCrashed = serviceCrashed.value,
                    ruleCount = ruleCount,
                    checks = deviceChecks.value,
                    uiState = uiState,
                    onOpenAccessibility = ::openAccessibilitySettings,
                    onRequestNotification = ::requestNotificationPermissionIfNeeded,
                    onOpenBatterySettings = onOpenBatterySettings,
                    onOpenAppDetails = ::openAppDetailsSettings,
                    onToggleSplash = onToggleSplash,
                    onTogglePopup = onTogglePopup,
                    onToggleToast = onToggleToast
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        syncStatusAndPermission()
        // Returning from accessibility settings can precede the service's DataStore load.
        resumeDelayJob?.cancel()
        resumeDelayJob = lifecycleScope.launch {
            delay(1_000)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) syncStatusAndPermission()
        }
    }

    override fun onPause() {
        resumeDelayJob?.cancel()
        resumeDelayJob = null
        super.onPause()
    }

    private fun syncStatusAndPermission() {
        refreshStatus()
        if (AdGuardAccessibilityService.isProtecting && !notificationPermissionPrompted) requestNotificationPermissionIfNeeded()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionPrompted = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun refreshStatus() {
        val protecting = AdGuardAccessibilityService.isProtecting
        // 每次回到前台重试一次，补回后台启动前台服务可能被系统拒绝的那次调用；状态已一致时跳过冗余 IPC。
        if (protecting && !GuardForegroundService.isRunning) {
            GuardForegroundService.start(this)
        } else if (!protecting && GuardForegroundService.isRunning) {
            GuardForegroundService.stop(this)
        }
        val appContext = applicationContext
        refreshJob?.cancel()
        refreshJob = lifecycleScope.launch {
            val checks = withContext(Dispatchers.IO) { DeviceCheckReader.read(appContext) }
            if (deviceChecks.value != checks) {
                deviceChecks.value = checks
            }
            updateCrashState(AdGuardAccessibilityService.isRunning, checks.accessibilityEnabled)
        }
    }

    private fun updateCrashState(running: Boolean, enabledInSystem: Boolean) {
        if (running || !enabledInSystem) {
            crashSuspectSince = 0L
            crashConfirmJob?.cancel()
            crashConfirmJob = null
            if (serviceCrashed.value) serviceCrashed.value = false
        } else if (crashSuspectSince == 0L) {
            crashSuspectSince = MonotonicClock.elapsedMs()
            crashConfirmJob?.cancel()
            crashConfirmJob = lifecycleScope.launch {
                delay(CRASH_CONFIRM_DELAY_MS)
                refreshStatus()
            }
        } else if (MonotonicClock.elapsedMs() - crashSuspectSince >= CRASH_CONFIRM_DELAY_MS) {
            if (!serviceCrashed.value) serviceCrashed.value = true
        }
    }

    private fun launchSettings(action: String, uri: android.net.Uri? = null, errorMessage: String? = null) {
        runCatching { startActivity(if (uri != null) Intent(action, uri) else Intent(action)) }.onFailure {
            if (errorMessage != null) Toast.makeText(this, errorMessage, Toast.LENGTH_SHORT).show() else openAppDetailsSettings()
        }
    }

    private fun openAccessibilitySettings() = launchSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS, errorMessage = "无法打开无障碍设置，请手动前往系统设置")
    private fun openAppDetailsSettings() = launchSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri(), "无法打开应用详情，请手动前往系统设置")
}

@Composable
private fun MainScreen(
    serviceRunning: Boolean,
    serviceCrashed: Boolean,
    ruleCount: Int,
    checks: DeviceChecks,
    uiState: SettingsUiState,
    onOpenAccessibility: () -> Unit,
    onRequestNotification: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenAppDetails: () -> Unit,
    onToggleSplash: (Boolean) -> Unit,
    onTogglePopup: (Boolean) -> Unit,
    onToggleToast: (Boolean) -> Unit
) {
    var currentTab by remember { mutableIntStateOf(0) }
    Scaffold(bottomBar = {
        NavigationBar {
            NavigationBarItem(currentTab == 0, { currentTab = 0 }, { Icon(Icons.Filled.Settings, "设置") }, label = { Text("设置") })
            NavigationBarItem(currentTab == 1, { currentTab = 1 }, { Icon(Icons.Filled.BarChart, "统计") }, label = { Text("战绩") })
        }
    }) { padding ->
        Column(Modifier.padding(padding)) {
            if (currentTab == 0) {
                SettingsTab(
                    serviceRunning = serviceRunning,
                    serviceCrashed = serviceCrashed,
                    ruleCount = ruleCount,
                    checks = checks,
                    uiState = uiState,
                    onOpenAccessibility = onOpenAccessibility,
                    onRequestNotification = onRequestNotification,
                    onOpenBatterySettings = onOpenBatterySettings,
                    onOpenAppDetails = onOpenAppDetails,
                    onToggleSplash = onToggleSplash,
                    onTogglePopup = onTogglePopup,
                    onToggleToast = onToggleToast
                )
            } else {
                StatsTab()
            }
        }
    }
}

@Composable
private fun SettingsTab(
    serviceRunning: Boolean,
    serviceCrashed: Boolean,
    ruleCount: Int,
    checks: DeviceChecks,
    uiState: SettingsUiState,
    onOpenAccessibility: () -> Unit,
    onRequestNotification: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenAppDetails: () -> Unit,
    onToggleSplash: (Boolean) -> Unit,
    onTogglePopup: (Boolean) -> Unit,
    onToggleToast: (Boolean) -> Unit
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        ServiceStatusCard(serviceRunning, serviceRunning && uiState.protection.enabled, serviceCrashed, ruleCount, onOpenAccessibility)
        if (uiState.readFailed) Text(
            if (uiState.readRetriesExhausted) "设置读取仍失败，自动操作保持暂停。请检查存储空间并重新开启无障碍服务。" else "设置读取失败，自动操作已暂停；净手会有限次重试。",
            Modifier.padding(top = 12.dp), color = Color(0xFFB91C1C), fontSize = 14.sp
        )
        Spacer(Modifier.height(16.dp))
        DeviceCheckCard(checks, serviceCrashed, onOpenAccessibility, onRequestNotification, onOpenBatterySettings, onOpenAppDetails)
        Spacer(Modifier.height(16.dp))
        SettingsGroupTitle("核心功能")
        ToggleSettingItem(Icons.Filled.FastForward, Color(0xFF2563EB), "开屏广告自动跳过", "开屏阶段识别广告线索后尝试点击“跳过”", uiState.protection.splashSkip, onToggleSplash)
        ToggleSettingItem(Icons.Filled.Close, Color(0xFFD97706), "弹窗广告自动关闭", "自动点击 X / 关闭 按钮", uiState.protection.popupClose, onTogglePopup)
        ToggleSettingItem(Icons.Filled.Notifications, Color(0xFF0EA5E9), "操作提示", "尝试跳过或关闭广告时弹出 Toast 提示", uiState.showToast, onToggleToast)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ServiceStatusCard(
    running: Boolean,
    protecting: Boolean,
    crashed: Boolean,
    ruleCount: Int,
    onOpenAccessibility: () -> Unit
) {
    val bg: Color
    val title: String
    val sub: String
    when {
        protecting -> {
            bg = BrandBlue
            title = "净手守护运行中"
            sub = "已加载 $ruleCount 条内置规则"
        }
        running -> {
            bg = Color(0xFF64748B)
            title = "防护功能已关闭"
            sub = "无障碍服务已连接，请在核心功能中开启至少一项"
        }
        crashed -> {
            bg = Color(0xFFD97706)
            title = "服务已开启但出现故障"
            sub = "守护进程曾被中断，请到无障碍设置中关闭后重新开启"
        }
        else -> {
            bg = Color(0xFFEF4444)
            title = "服务未开启"
            sub = "请开启无障碍服务以启用广告防护"
        }
    }
    Card(Modifier.fillMaxWidth(), RoundedCornerShape(16.dp), CardDefaults.cardColors(containerColor = bg)) {
        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text(sub, Modifier.padding(top = 4.dp), fontSize = 12.sp, color = Color.White.copy(alpha = 0.8f))
            if (!running) {
                Button(onOpenAccessibility, Modifier.padding(top = 12.dp), colors = ButtonDefaults.buttonColors(containerColor = Color.White)) {
                    Text(if (crashed) "去重新开启" else "开启服务", color = bg, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun DeviceCheckCard(
    checks: DeviceChecks,
    serviceCrashed: Boolean,
    onOpenAccessibility: () -> Unit,
    onRequestNotification: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenAppDetails: () -> Unit
) {
    SettingsGroupTitle("设备自检")
    Card(Modifier.fillMaxWidth().padding(bottom = 8.dp), RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(vertical = 4.dp)) {
            val accOk = checks.accessibilityEnabled && !serviceCrashed
            val accSub = if (accOk) "已开启" else if (serviceCrashed) "服务进程故障，需在系统设置中关闭后重新开启" else "未开启，广告拦截不会生效"
            CheckRow(accOk, "无障碍服务", accSub, if (serviceCrashed) "去重新开启" else "去开启", onOpenAccessibility)
            if (!accOk) Text(stringResource(R.string.accessibility_app_control_hint), Modifier.padding(horizontal = 14.dp, vertical = 6.dp), fontSize = 12.sp, color = Color(0xFF92400E))
            CheckRow(checks.notificationAllowed, "通知权限", checks.notificationSubtitle(serviceCrashed), "去授权", onRequestNotification)
            CheckRow(checks.batteryOptimizationIgnored, "电池优化白名单", if (checks.batteryOptimizationIgnored) "已忽略电池优化" else "未加入，后台容易被系统清理", "去设置", onOpenBatterySettings)
            if (!checks.batteryOptimizationIgnored) Text("进入电池优化列表后找到净手，设为不优化；若未显示，先切换到全部应用。厂商的自启动权限需单独开启，覆盖安装后请重新检查。", Modifier.padding(horizontal = 14.dp), fontSize = 11.sp, color = SlateGray)
            HorizontalDivider(color = Color(0xFFE2E8F0))
            CheckRow(null, "自启动", "厂商私有开关，净手读不到。若重启后不自动守护，请到系统设置里开启自启动。", "去设置", onOpenAppDetails)
        }
    }
}

@Composable
private fun CheckRow(passed: Boolean?, title: String, subtitle: String, actionText: String, onAction: () -> Unit) {
    val icon: ImageVector
    val tint: Color
    val subColor: Color
    when (passed) {
        true -> {
            icon = Icons.Filled.CheckCircle
            tint = Color(0xFF22C55E)
            subColor = SlateGray
        }
        false -> {
            icon = Icons.Filled.Warning
            tint = Color(0xFFF59E0B)
            subColor = Color(0xFFF59E0B)
        }
        null -> {
            icon = Icons.Filled.Info
            tint = SlateGray
            subColor = SlateGray
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = if (passed == null) 14.dp else 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, fontSize = 11.sp, color = subColor)
        }
        if (passed != true) TextButton(onClick = onAction) { Text(actionText) }
    }
}

@Composable
private fun SettingsGroupTitle(title: String) =
    Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = SlateGray, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))

@Composable
private fun ToggleSettingItem(icon: ImageVector, iconColor: Color, title: String, subtitle: String, checked: Boolean, onToggle: (Boolean) -> Unit) =
    Card(Modifier.fillMaxWidth().padding(bottom = 2.dp), RoundedCornerShape(8.dp)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp), Alignment.Center) { Icon(icon, title, tint = iconColor, modifier = Modifier.size(22.dp)) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(subtitle, fontSize = 11.sp, color = SlateGray)
            }
            Switch(checked, onToggle, colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Color(0xFF22C55E)))
        }
    }

@Composable
private fun StatsTab() {
    val viewModel: StatsViewModel = viewModel()
    LaunchedEffect(viewModel) { viewModel.refreshDateIfChanged() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshDateIfChanged() }
    val stats by viewModel.todayStats.collectAsStateWithLifecycle()
    val topApps by viewModel.topBlockedApps.collectAsStateWithLifecycle()
    val trend by viewModel.last7Days.collectAsStateWithLifecycle()
    var showClearConfirm by remember { mutableStateOf(false) }

    if (showClearConfirm) AlertDialog(
        onDismissRequest = { showClearConfirm = false },
        title = { Text("清除统计数据") },
        text = { Text("确定要清空所有历史广告操作统计记录吗？此操作不可撤销。") },
        confirmButton = {
            TextButton({
                showClearConfirm = false
                viewModel.clearStats()
            }) { Text("清除", color = Color(0xFFEF4444)) }
        },
        dismissButton = { TextButton({ showClearConfirm = false }) { Text("取消") } }
    )

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(stringResource(R.string.stats_today), fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 16.dp))
        Card(Modifier.fillMaxWidth(), RoundedCornerShape(12.dp)) {
            Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(((stats[StatType.AD_SKIPPED] ?: 0) + (stats[StatType.AD_POPUP_CLOSED] ?: 0)).toString(), fontSize = 36.sp, fontWeight = FontWeight.ExtraBold, color = BrandBlue)
                Text(stringResource(R.string.stats_ad_blocked), fontSize = 12.sp, color = SlateGray)
            }
        }
        Text(stringResource(R.string.stats_ad_target_gone, (stats[StatType.AD_SKIP_TARGET_GONE] ?: 0) + (stats[StatType.AD_POPUP_TARGET_GONE] ?: 0)), Modifier.padding(top = 12.dp, bottom = 16.dp), fontSize = 11.sp, color = SlateGray)
        if (trend.isNotEmpty()) SectionCard(stringResource(R.string.stats_trend_title)) { TrendChart(trend) }
        if (topApps.isNotEmpty()) {
            SectionCard(stringResource(R.string.stats_top_apps_title), titleBottomPadding = 8.dp) {
                topApps.forEach { app ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(app.displayName, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            if (app.displayName != app.packageName) Text(app.packageName, fontSize = 10.sp, color = SlateGray)
                        }
                        Text("${app.count} 次", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = BrandBlue)
                    }
                }
            }
        }
        OutlinedButton({ showClearConfirm = true }, Modifier.fillMaxWidth()) { Text("清除统计数据") }
    }
}

@Composable
private fun SectionCard(title: String, titleBottomPadding: Dp = 12.dp, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = titleBottomPadding))
            content()
        }
    }
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun TrendChart(buckets: List<StatsViewModel.DayBucket>) {
    val maxCount = (buckets.maxOfOrNull { it.count } ?: 1).coerceAtLeast(1)
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.Bottom) {
        buckets.forEach { bucket ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                Text(bucket.count.toString(), fontSize = 10.sp, color = SlateGray)
                Box(Modifier.padding(top = 4.dp, bottom = 6.dp).width(14.dp).height((4 + 56 * bucket.count / maxCount).dp).background(if (bucket.count > 0) BrandBlue else Color(0xFFE2E8F0), RoundedCornerShape(4.dp)))
                Text(bucket.label, fontSize = 9.sp, color = SlateGray)
            }
        }
    }
}
