package io.github.rhythmcache.dioxamine

import io.github.rhythmcache.dioxamine.ui.liquid.drawIntoBottomInset
import io.github.rhythmcache.dioxamine.ui.liquid.LocalBottomBarInset

import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.ui.text.style.TextOverflow
import android.os.Build
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.rhythmcache.dioxamine.adb.*
import io.github.rhythmcache.dioxamine.core.*
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import io.github.rhythmcache.dioxamine.ui.liquid.LiquidBottomTabs
import io.github.rhythmcache.dioxamine.ui.liquid.LocalLiquidGlassEnabled
import kotlin.math.roundToInt
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.offset
import io.github.rhythmcache.dioxamine.fastboot.FastbootTopTab
import io.github.rhythmcache.dioxamine.ui.liquid.ScrcpySwitcher
import io.github.rhythmcache.dioxamine.ui.liquid.FastbootSwitcher
import io.github.rhythmcache.dioxamine.ui.liquid.AdbSwitcher
import io.github.rhythmcache.dioxamine.ui.liquid.LiquidTabItem
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.foundation.layout.Box
import io.github.rhythmcache.dioxamine.ui.liquid.LocalDropletPosition
import kotlin.math.abs
import io.github.rhythmcache.dioxamine.fastboot.FastbootScreen
import io.github.rhythmcache.dioxamine.fastboot.FastbootViewModel
import io.github.rhythmcache.dioxamine.fastboot.ListenForFastbootDevices
import io.github.rhythmcache.dioxamine.scrcpy.ScrcpyScreen
import io.github.rhythmcache.dioxamine.scrcpy.ScrcpyViewModel
import io.github.rhythmcache.dioxamine.settings.SettingsScreen
import io.github.rhythmcache.dioxamine.plugin.PluginHost
import io.github.rhythmcache.dioxamine.plugin.PluginHostState
import io.github.rhythmcache.dioxamine.plugin.PluginsScreen
import io.github.rhythmcache.dioxamine.dsh.DshDeviceControls
import io.github.rhythmcache.dioxamine.dsh.DshRuntime
import io.github.rhythmcache.adb.AdbDeviceMode
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File

// ---------------------------------------------------------------------------
// Navigation
// ---------------------------------------------------------------------------

enum class Tab(@StringRes val labelRes: Int, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    ADB(R.string.tab_adb, Icons.Filled.PhoneAndroid),
    SCRCPY(R.string.tab_scrcpy, Icons.AutoMirrored.Filled.ScreenShare),
    FASTBOOT(R.string.tab_fastboot, Icons.Filled.Bolt),
    PLUGINS(R.string.tab_plugins, CreativeWorkshopIcon),
    SETTINGS(R.string.tab_settings, Icons.Filled.Settings)
}

class MainActivity : AppCompatActivity() {
    companion object {
        // Owner-token pattern: prevents a disposing/unmounting screen from clobbering a newly active
        // screen's key interceptor during overlapping Compose transitions or recomposition.
        private var interceptorOwner: Any? = null
        private var activeInterceptor: ((KeyEvent) -> Boolean)? = null

        fun setKeyEventInterceptor(owner: Any, interceptor: (KeyEvent) -> Boolean) {
            interceptorOwner = owner
            activeInterceptor = interceptor
        }

        fun clearKeyEventInterceptor(owner: Any) {
            if (interceptorOwner === owner) {
                interceptorOwner = null
                activeInterceptor = null
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (activeInterceptor?.invoke(event) == true) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installSplashScreen()
        enableEdgeToEdge()

        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (prefs.getBoolean("keep_alive_enabled", false)) {
            DioxForegroundService.start(this)
        }

        setContent {
            val context = LocalContext.current
            val prefsState = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
            var currentAppTheme by remember {
                mutableStateOf(
                    runCatching { AppTheme.valueOf(prefsState.getString("theme_mode", "SYSTEM") ?: "SYSTEM") }
                        .getOrDefault(AppTheme.SYSTEM)
                )
            }

            var currentUseMonet by remember {
                mutableStateOf(prefsState.getBoolean("use_monet", false))
            }
            var liquidGlass by remember {
                mutableStateOf(prefsState.getBoolean("liquid_glass_enabled", true))
            }

            DisposableEffect(Unit) {
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
                    if (key == "theme_mode") {
                        currentAppTheme = runCatching { AppTheme.valueOf(prefs.getString("theme_mode", "SYSTEM") ?: "SYSTEM") }
                            .getOrDefault(AppTheme.SYSTEM)
                    } else if (key == "use_monet") {
                        currentUseMonet = prefs.getBoolean("use_monet", false)
                    } else if (key == "liquid_glass_enabled") {
                        liquidGlass = prefs.getBoolean("liquid_glass_enabled", true)
                    }
                }
                prefsState.registerOnSharedPreferenceChangeListener(listener)
                onDispose { prefsState.unregisterOnSharedPreferenceChangeListener(listener) }
            }

            DioxamineTheme(appTheme = currentAppTheme, useMonet = currentUseMonet) {
                DioxamineApp(keyDir = filesDir, liquidGlass = liquidGlass && Build.VERSION.SDK_INT >= 31)
            }
        }
    }
}

@Composable
fun DioxamineApp(keyDir: File, liquidGlass: Boolean) {
    val context = LocalContext.current
    var selectedTab by rememberSaveable { mutableStateOf(Tab.ADB) }
    val pluginHost = remember { PluginHostState() }
    val vm: AdbViewModel = viewModel(factory = object : androidx.lifecycle.ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return AdbViewModel(keyDir, context.applicationContext) as T
        }
    })
    val fastbootVm: FastbootViewModel = viewModel()
    val scrcpyVm: ScrcpyViewModel = viewModel()
    LaunchedEffect(Unit) {
        io.github.rhythmcache.dioxamine.adb.shell.ShellSessionManager.initialize(context)
    }

    val coroutineScope = rememberCoroutineScope()
    DisposableEffect(vm, fastbootVm) {
        DshRuntime.register(
            adbClient = { vm.activeClient() },
            adbDevice = { vm.activeDeviceId?.let { vm.devices[it] } },
            fastbootClient = { fastbootVm.activeClient() },
            fastbootDevice = { fastbootVm.connectedDeviceId?.let { id -> fastbootVm.devices[id] } },
            deviceControls = DshDeviceControls.fromViewModels(vm, fastbootVm),
        )
        onDispose { DshRuntime.clear() }
    }
    val pluginRepo = remember { io.github.rhythmcache.dioxamine.plugin.PluginRepository(context.applicationContext, coroutineScope) }
    val pluginUpdates by pluginRepo.availableUpdates.collectAsState()
    val pluginUpdateCount = pluginUpdates.size
    val permissionStore = remember { io.github.rhythmcache.dioxamine.plugin.PluginPermissionStore(context.applicationContext) }
    val permissionGate = remember { io.github.rhythmcache.dioxamine.plugin.PluginPermissionGate(store = permissionStore) }
    val dialogGate = remember { io.github.rhythmcache.dioxamine.plugin.PluginDialogGate() }
    val safBridge = remember { io.github.rhythmcache.dioxamine.plugin.PluginSafBridge(context.applicationContext) }

    io.github.rhythmcache.dioxamine.plugin.PluginPermissionDialogHost(permissionGate)
    io.github.rhythmcache.dioxamine.plugin.PluginDialogHost(dialogGate)
    io.github.rhythmcache.dioxamine.plugin.PluginSafLauncherHost(safBridge)

    ListenForUsbDevices(vm)
    ListenForFastbootDevices(fastbootVm)

    val adbConnectedCount = vm.devices.values.count { it.state is ConnectionState.Connected }
    val fastbootConnectedCount = if (fastbootVm.isConnected) 1 else fastbootVm.devices.size

    LaunchedEffect(adbConnectedCount, fastbootConnectedCount) {
        DioxForegroundService.updateDeviceCounts(context, adbConnectedCount, fastbootConnectedCount)
    }

    var isScrcpyFullScreen by remember { mutableStateOf(false) }
    val isPluginActive = pluginHost.isForeground

    DisposableEffect(isScrcpyFullScreen) {
        val activity = context as? ComponentActivity
        val window = activity?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            if (isScrcpyFullScreen) {
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            val activityOnDispose = context as? ComponentActivity
            val windowOnDispose = activityOnDispose?.window
            if (windowOnDispose != null) {
                WindowCompat.getInsetsController(windowOnDispose, windowOnDispose.decorView)
                .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    val imeInsets = WindowInsets.ime
    val density = LocalDensity.current
    val isImeVisible by remember(imeInsets, density) {
        derivedStateOf { imeInsets.getBottom(density) > 0 }
    }
    val isFullScreen = isScrcpyFullScreen || isPluginActive
    val hideBottomBar = isFullScreen || isImeVisible

    // Navigate back to ADB home tab before exiting app
    BackHandler(enabled = selectedTab != Tab.ADB && !hideBottomBar) {
        selectedTab = Tab.ADB
    }

    // Exit Scrcpy fullscreen on back gesture
    BackHandler(enabled = isScrcpyFullScreen) {
        isScrcpyFullScreen = false
    }

    val page: @Composable (PaddingValues) -> Unit = { padding ->
            val layoutDirection = LocalLayoutDirection.current
            val contentPadding = remember(padding, isImeVisible, layoutDirection) {
                if (isImeVisible) {
                    PaddingValues(
                        start = padding.calculateStartPadding(layoutDirection),
                        top = padding.calculateTopPadding(),
                        end = padding.calculateEndPadding(layoutDirection),
                        bottom = 0.dp
                    )
                } else {
                    padding
                }
            }
            Box(
                modifier = if (isFullScreen) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier
                        .padding(contentPadding)
                        .consumeWindowInsets(contentPadding)
                        .fillMaxSize()
                    // Keep the last list item clear of the floating glass bar.
                    .padding(bottom = if (liquidGlass) 88.dp else 0.dp)
                }
            ) {
                CompositionLocalProvider(
                    LocalBottomBarInset provides if (liquidGlass) 88.dp else 0.dp,
                ) {
                when (selectedTab) {
                    Tab.ADB -> AdbScreen(vm)
                    Tab.SCRCPY -> ScrcpyScreen(vm, scrcpyVm = scrcpyVm, onFullScreenChange = { isScrcpyFullScreen = it })
                    Tab.FASTBOOT -> FastbootScreen(fastbootVm)
                    Tab.PLUGINS -> PluginsScreen(
                        repo = pluginRepo,
                        permissionGate = permissionGate,
                        permissionStore = permissionStore,
                        host = pluginHost,
                    )
                    Tab.SETTINGS -> SettingsScreen(vm)
                }
                }
            }
    }

    if (!liquidGlass) {
        Scaffold(
            bottomBar = {
                if (!hideBottomBar) {
                    NavigationBar {
                        Tab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = selectedTab == tab,
                                onClick = { selectedTab = tab },
                                icon = {
                                    if (tab == Tab.PLUGINS && pluginUpdateCount > 0) {
                                        BadgedBox(
                                            badge = {
                                                Badge {
                                                    Text(if (pluginUpdateCount > 99) "99+" else pluginUpdateCount.toString())
                                                }
                                            },
                                        ) {
                                            Icon(tab.icon, contentDescription = stringResource(tab.labelRes))
                                        }
                                    } else {
                                        Icon(tab.icon, contentDescription = stringResource(tab.labelRes))
                                    }
                                },
                                label = { Text(stringResource(tab.labelRes)) }
                            )
                        }
                    }
                }
            }
        ) { padding ->
            page(padding)
        }
    } else {
        // Liquid glass (Kyant0 AndroidLiquidGlass): the page is recorded as the backdrop and
        // the floating bar samples it. Only this copy of the page is composed.
        val backdrop = rememberLayerBackdrop()
        Box(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                bottomBar = {},
                containerColor = Color.Transparent,
            ) { padding ->
                CompositionLocalProvider(LocalLiquidGlassEnabled provides true) {
                    Box(modifier = Modifier.fillMaxSize().layerBackdrop(backdrop)) {
                        page(padding)
                    }
                }
            }
            // The workshop's "installed / browse" switcher uses the same glass, drawn above
            // the page so it samples the page behind it (and never itself).
            if (selectedTab == Tab.PLUGINS && !isFullScreen) {
                val switchLabels = io.github.rhythmcache.dioxamine.plugin.PluginTopTab.entries.map {
                    stringResource(it.labelRes)
                }
                LiquidBottomTabs(
                    selectedTabIndex = {
                        io.github.rhythmcache.dioxamine.plugin.PluginTopTab.entries
                            .indexOf(io.github.rhythmcache.dioxamine.plugin.WorkshopSwitcher.selected)
                            .coerceAtLeast(0)
                    },
                    onTabSelected = {
                        io.github.rhythmcache.dioxamine.plugin.WorkshopSwitcher.selected =
                            io.github.rhythmcache.dioxamine.plugin.PluginTopTab.entries[it]
                    },
                    backdrop = backdrop,
                    tabsCount = io.github.rhythmcache.dioxamine.plugin.PluginTopTab.entries.size,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 8.dp, start = 16.dp, end = 16.dp),
                ) {
                    io.github.rhythmcache.dioxamine.plugin.PluginTopTab.entries.forEachIndexed { index, tab ->
                        LiquidTabItem(icon = tab.icon, label = switchLabels[index], index = index)
                    }
                }
            }
            // The ADB and Fastboot pages have a switcher at the top of the page, the scrcpy
            // page one at the top of its lower panel. All use the same glass as the bars.
            @Composable
            fun glassSwitcher(
                labels: List<String>,
                selected: () -> Int,
                onSelect: (Int) -> Unit,
                modifier: Modifier,
                enabled: (Int) -> Boolean = { true },
            ) {
                LiquidBottomTabs(
                    selectedTabIndex = selected,
                    onTabSelected = onSelect,
                    backdrop = backdrop,
                    tabsCount = labels.size,
                    modifier = modifier,
                ) {
                    labels.forEachIndexed { index, label ->
                        LiquidTabItem(icon = null, label = label, index = index, enabled = enabled(index))
                    }
                }
            }
            val topSwitcher = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 8.dp, start = 16.dp, end = 16.dp)
            when (selectedTab) {
                Tab.ADB -> if (!isFullScreen && AdbSwitcher.visible) {
                    val labels = listOf(stringResource(R.string.adb_subtab_builtin), stringResource(R.string.adb_subtab_adb_shell))
                    glassSwitcher(labels, { AdbSwitcher.selected }, { AdbSwitcher.selected = it }, topSwitcher)
                }
                Tab.FASTBOOT -> if (!isFullScreen) {
                    val labels = FastbootTopTab.entries.map { stringResource(it.labelRes) }
                    glassSwitcher(labels, { FastbootSwitcher.selected }, { FastbootSwitcher.selected = it }, topSwitcher)
                }
                Tab.SCRCPY -> if (ScrcpySwitcher.panelVisible) {
                    val labels = listOf(
                        stringResource(R.string.scrcpy_tab_configurator),
                        stringResource(R.string.scrcpy_tab_logs),
                        stringResource(R.string.scrcpy_tab_recordings),
                    )
                    // Placed just below the top of scrcpy's lower panel, which the page reports.
                    val panelSwitcher = Modifier
                        .align(Alignment.TopStart)
                        .offset { IntOffset(0, (ScrcpySwitcher.panelTop + 8.dp.toPx()).roundToInt()) }
                        .padding(start = 16.dp, end = 16.dp)
                        .fillMaxWidth()
                    glassSwitcher(
                        labels,
                        { ScrcpySwitcher.selected },
                        { index ->
                            // The first two tabs need a connected device; recordings is always available.
                            if (index == 2 || ScrcpySwitcher.deviceConnected) ScrcpySwitcher.selected = index
                        },
                        panelSwitcher,
                        // The first two tabs need a connected device; recordings is always available.
                        enabled = { index -> index == 2 || ScrcpySwitcher.deviceConnected },
                    )
                }
                else -> Unit
            }
            if (!hideBottomBar) {
                val tabLabels = Tab.entries.map { stringResource(it.labelRes) }
                // One stable provider, so the bar does not see a new lambda on every recomposition.
                val selectedTabState = rememberUpdatedState(selectedTab)
                val selectedIndexProvider = remember {
                    { Tab.entries.indexOf(selectedTabState.value).coerceAtLeast(0) }
                }
                LiquidBottomTabs(
                    selectedTabIndex = selectedIndexProvider,
                    onTabSelected = { selectedTab = Tab.entries[it] },
                    backdrop = backdrop,
                    tabsCount = Tab.entries.size,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                ) {
                    Tab.entries.forEachIndexed { index, tab ->
                        LiquidTabItem(
                            icon = tab.icon,
                            label = tabLabels[index],
                            index = index,
                            badgeCount = if (tab == Tab.PLUGINS) pluginUpdateCount else 0,
                        )
                    }
                }
            }
        }
    }

    // The live plugin WebView lives at the app root, outside the tab switch, so a
    // parked plugin survives ADB / Scrcpy / Fastboot / Settings. The host draws
    // nothing when no plugin is open, so the normal tab content stays untouched.
    // isPluginActive is derived from the host state above, so the bottom bar reacts
    // in the same composition instead of one frame later.
    // Always composed: a parked plugin's WebView must survive while other tabs are used.
    // PluginHost itself draws nothing when no plugin is open and stays zero-sized while
    // the plugin is parked.
    PluginHost(
        host = pluginHost,
        vm = vm,
        fastbootVm = fastbootVm,
        repo = pluginRepo,
        permissionGate = permissionGate,
        dialogGate = dialogGate,
        safBridge = safBridge,
    )
}

