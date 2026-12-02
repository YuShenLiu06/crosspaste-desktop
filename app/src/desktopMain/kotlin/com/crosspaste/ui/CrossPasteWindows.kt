package com.crosspaste.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.window.ApplicationScope
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import coil3.memory.MemoryCache
import com.crosspaste.app.AppFileChooser
import com.crosspaste.app.AppLaunchState
import com.crosspaste.app.DesktopAppLaunch
import com.crosspaste.app.DesktopAppWindowManager
import com.crosspaste.app.WindowInfo
import com.crosspaste.app.WindowTrigger
import com.crosspaste.app.generated.resources.Res
import com.crosspaste.app.generated.resources.crosspaste
import com.crosspaste.app.generated.resources.crosspaste_mac
import com.crosspaste.config.DesktopConfigManager
import com.crosspaste.platform.Platform
import com.crosspaste.ui.tray.TrayView
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.koinInject
import java.awt.Dialog
import kotlin.time.Duration.Companion.seconds

private val windowIdleTimeout = 30.seconds
private val historySwitchTimeout = 2.seconds

internal class MainWindowDrafts {
    var sourcePattern by mutableStateOf("")
    var proxy by mutableStateOf<ProxySettingsDraft?>(null)
    var proxyExpanded by mutableStateOf(false)
}

internal data class ProxySettingsDraft(
    val useManualProxy: Boolean,
    val protocol: String,
    val hostname: String,
    val port: String,
)

internal val LocalMainWindowDrafts = staticCompositionLocalOf<MainWindowDrafts> { error("No main window drafts") }

internal fun handleFirstLaunch(
    firstLaunch: Boolean,
    firstLaunchCompleted: Boolean,
    showMainWindow: () -> Unit,
    markFirstLaunchCompleted: () -> Unit,
) {
    if (firstLaunch && !firstLaunchCompleted) {
        showMainWindow()
        markFirstLaunchCompleted()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun ApplicationScope.CrossPasteWindows(exiting: Boolean) {
    val platform = koinInject<Platform>()
    val isMacos = remember { platform.isMacos() }
    val isWindows = remember { platform.isWindows() }
    val isLinux = remember { platform.isLinux() }

    val windowIcon: Painter? =
        if (isMacos) {
            painterResource(Res.drawable.crosspaste_mac)
        } else if (isWindows || isLinux) {
            painterResource(Res.drawable.crosspaste)
        } else {
            null
        }

    if (!exiting && isMacos) {
        MacApplicationMenu()
    }

    if (!exiting && windowIcon != null) {
        TrayView(windowIcon)
    }

    val appLaunch = koinInject<DesktopAppLaunch>()
    val appLaunchState = koinInject<AppLaunchState>()
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val configManager = koinInject<DesktopConfigManager>()

    LaunchedEffect(Unit) {
        configManager.config
            .map { it.showPastePanelButton }
            .distinctUntilChanged()
            .collect { shown ->
                if (shown) {
                    appWindowManager.showPastePanelButton()
                } else {
                    appWindowManager.hidePastePanelButton()
                }
            }
    }

    LaunchedEffect(Unit) {
        configManager.config
            .map { it.showPastePanelButton }
            .distinctUntilChanged()
            .flatMapLatest { enabled ->
                if (enabled) appWindowManager.fullscreenOverPastePanelButton else flowOf(false)
            }.collect { fullscreen ->
                appWindowManager.suppressPastePanelButton(fullscreen)
            }
    }

    LaunchedEffect(Unit) {
        handleFirstLaunch(
            firstLaunch = appLaunchState.firstLaunch,
            firstLaunchCompleted = appLaunch.firstLaunchCompleted.value,
            showMainWindow = {
                appWindowManager.showMainWindow(WindowTrigger.SYSTEM)
            },
            markFirstLaunchCompleted = {
                appLaunch.setFirstLaunchCompleted(true)
            },
        )
    }

    val mainWindowInfo by appWindowManager.mainWindowInfo.collectAsState()
    val searchWindowInfo by appWindowManager.searchWindowInfo.collectAsState()
    val appFileChooser = koinInject<AppFileChooser>()
    var canReleaseMainOnSwitch by remember { mutableStateOf(false) }
    val releaseMainEarly: (() -> Boolean)? =
        if (canReleaseMainOnSwitch && searchWindowInfo.isInteractiveHistoryOpen()) {
            {
                !appWindowManager.getCurrentMainWindowInfo().show &&
                    appWindowManager.getCurrentSearchWindowInfo().isInteractiveHistoryOpen() &&
                    !appFileChooser.showFileDialog.value &&
                    appWindowManager.mainComposeWindow?.ownedWindows?.none { it is Dialog && it.isDisplayable } == true
            }
        } else {
            null
        }
    val mainMounted = retainWindowWhileIdle(mainWindowInfo.show, releaseMainEarly)
    val mainWindowState = rememberSaveableStateHolder()
    // The native window can be destroyed while these two settings fields still have edits.
    val drafts = remember { MainWindowDrafts() }
    if (mainMounted) {
        // Keep the navigation state across disposal while giving each window a new controller.
        mainWindowState.SaveableStateProvider("mainWindow") {
            val navController = rememberNavController()
            val entry by navController.currentBackStackEntryAsState()
            SideEffect {
                val destination = entry?.destination
                if (destination != null) {
                    if (!destination.hasRoute<SourceControl>()) drafts.sourcePattern = ""
                    if (!destination.hasRoute<Extension>()) {
                        drafts.proxy = null
                        drafts.proxyExpanded = false
                    }
                }
                // Keep the full idle period on forms and settings pages that hold local edits.
                canReleaseMainOnSwitch =
                    destination?.let {
                        it.hasRoute<Devices>() || it.hasRoute<About>() || it.hasRoute<ChangeLog>()
                    } == true
            }
            CompositionLocalProvider(
                LocalNavHostController provides navController,
                LocalMainWindowDrafts provides drafts,
            ) {
                MainWindow(windowIcon)
            }
        }
    }

    val searchMounted = retainWindowWhileIdle(searchWindowInfo.show)
    if (searchMounted) {
        SearchWindow(windowIcon)
    }

    val pastePanelButtonInfo by appWindowManager.pastePanelButtonInfo.collectAsState()
    if (pastePanelButtonInfo.show) {
        PastePanelButtonWindow(windowIcon)
    }

    val pastePanelWindowInfo by appWindowManager.pastePanelWindowInfo.collectAsState()
    val pastePanelMounted = retainWindowWhileIdle(pastePanelWindowInfo.show)
    if (pastePanelMounted) {
        PastePanelWindow(windowIcon)
    }

    val bubbleWindowInfo by appWindowManager.bubbleWindowInfo.collectAsState()
    if (bubbleWindowInfo.show) {
        BubbleWindow(windowIcon)
    }

    val memoryCache = koinInject<MemoryCache>()
    val hasMountedContent = mainMounted || searchMounted || pastePanelMounted || bubbleWindowInfo.show
    var hadMountedContent by remember { mutableStateOf(false) }
    LaunchedEffect(hasMountedContent, exiting) {
        if (hasMountedContent) {
            hadMountedContent = true
        } else if (hadMountedContent && !exiting) {
            hadMountedContent = false
            memoryCache.clear()
            appWindowManager.releaseIdleWindowMemory()
        }
    }
}

private fun WindowInfo.isInteractiveHistoryOpen(): Boolean = show && trigger != WindowTrigger.PREVIEW

@Composable
private fun retainWindowWhileIdle(
    visible: Boolean,
    releaseEarly: (() -> Boolean)? = null,
): Boolean {
    var retained by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible) {
            retained = true
        } else if (retained) {
            delay(windowIdleTimeout)
            retained = false
        }
    }
    if (!visible && releaseEarly != null) {
        val canReleaseEarly by rememberUpdatedState(releaseEarly)
        LaunchedEffect(Unit) {
            delay(historySwitchTimeout)
            if (canReleaseEarly()) retained = false
        }
    }
    return visible || retained
}
