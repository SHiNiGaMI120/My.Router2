package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.ui.components.ConfirmActionDialog
import com.example.ui.components.DataPlanSettingsDialog
import com.example.ui.components.FlyboxFeedbackBanner
import com.example.ui.screens.AdvancedSettingsScreen
import com.example.ui.screens.BlockedDevicesScreen
import com.example.ui.screens.ConnectedDevicesScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.LoginScreen
import com.example.ui.screens.OrangeAccountScreen
import com.example.ui.theme.DangerCoral
import com.example.ui.theme.OrangeBright
import com.example.ui.theme.OrangePrimary
import com.example.ui.viewmodel.AppTab
import com.example.ui.viewmodel.PendingConfirmAction
import com.example.ui.viewmodel.RouterViewModel

private data class NavDestination(
    val tab: AppTab,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val Destinations = listOf(
    NavDestination(
        tab = AppTab.DASHBOARD,
        labelRes = R.string.nav_home,
        selectedIcon = Icons.Rounded.Home,
        unselectedIcon = Icons.Outlined.Home,
        testTag = "nav_dashboard"
    ),
    NavDestination(
        tab = AppTab.DEVICES,
        labelRes = R.string.nav_devices,
        selectedIcon = Icons.Rounded.Devices,
        unselectedIcon = Icons.Outlined.Devices,
        testTag = "nav_devices"
    ),
    NavDestination(
        tab = AppTab.BLOCKED,
        labelRes = R.string.nav_blocked,
        selectedIcon = Icons.Rounded.Block,
        unselectedIcon = Icons.Outlined.Block,
        testTag = "nav_blocked"
    ),
    NavDestination(
        tab = AppTab.ORANGE,
        labelRes = R.string.nav_orange,
        selectedIcon = Icons.Rounded.AccountCircle,
        unselectedIcon = Icons.Outlined.AccountCircle,
        testTag = "nav_orange"
    ),
    NavDestination(
        tab = AppTab.ADVANCED,
        labelRes = R.string.nav_advanced,
        selectedIcon = Icons.Rounded.Settings,
        unselectedIcon = Icons.Outlined.Settings,
        testTag = "nav_advanced"
    )
)

@Composable
fun FlyboxApp(
    viewModel: RouterViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    // Pause auto-refresh when app goes to background
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> viewModel.setForegroundActive(true)
                Lifecycle.Event.ON_PAUSE -> viewModel.setForegroundActive(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.setForegroundActive(false)
        }
    }

    // Return to Dashboard tab from secondary tabs via hardware/gesture back
    BackHandler(enabled = uiState.isAuthenticated && uiState.activeTab != AppTab.DASHBOARD) {
        viewModel.selectTab(AppTab.DASHBOARD)
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (!uiState.isAuthenticated) {
                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    contentWindowInsets = WindowInsets.safeDrawing
                ) { innerPadding ->
                    LoginScreen(
                        uiState = uiState,
                        onHostChanged = viewModel::onHostChanged,
                        onUsernameChanged = viewModel::onUsernameChanged,
                        onPasswordChanged = viewModel::onPasswordChanged,
                        onConnectClick = viewModel::connectAndLogin,
                        onDeleteSavedClick = {
                            viewModel.requestConfirmAction(PendingConfirmAction.DeleteSavedCredentials)
                        },
                        modifier = Modifier.padding(innerPadding)
                    )
                }
            } else {
                val blockedCount = uiState.snapshot.blockedDevices.size
                val connectedCount = uiState.snapshot.connectedDevices.size

                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val useRail = maxWidth >= 700.dp

                    val contentArea: @Composable (Modifier) -> Unit = { contentModifier ->
                        Box(
                            contentAlignment = Alignment.TopCenter,
                            modifier = contentModifier.fillMaxSize()
                        ) {
                            Crossfade(
                                targetState = uiState.activeTab,
                                label = "tab_crossfade",
                                modifier = Modifier
                                    .fillMaxSize()
                                    .widthIn(max = 760.dp)
                            ) { tab ->
                                when (tab) {
                                    AppTab.DASHBOARD -> DashboardScreen(
                                        uiState = uiState,
                                        onRefreshClick = viewModel::refreshNow,
                                        onSettingsClick = viewModel::openPlanSettings,
                                        onLogoutClick = viewModel::logout,
                                        onRebootClick = {
                                            viewModel.requestConfirmAction(PendingConfirmAction.RebootRouter)
                                        },
                                        onOpenDevices = { viewModel.selectTab(AppTab.DEVICES) },
                                        onOpenBlocked = { viewModel.selectTab(AppTab.BLOCKED) },
                                        onOpenOrange = { viewModel.selectTab(AppTab.ORANGE) },
                                        onCopyMacStructureClick = viewModel::fetchMacFilterStructure
                                    )
                                    AppTab.DEVICES -> ConnectedDevicesScreen(
                                        uiState = uiState,
                                        onSearchChanged = viewModel::onSearchQueryChanged,
                                        onBandFilterChanged = viewModel::onBandFilterChanged,
                                        onRefreshClick = viewModel::refreshNow,
                                        onBlockDeviceClick = { device ->
                                            viewModel.requestConfirmAction(PendingConfirmAction.BlockDevice(device))
                                        },
                                        onUnblockDeviceClick = { device ->
                                            viewModel.requestConfirmAction(PendingConfirmAction.UnblockConnectedDevice(device))
                                        }
                                    )
                                    AppTab.BLOCKED -> BlockedDevicesScreen(
                                        uiState = uiState,
                                        onRefreshClick = viewModel::refreshNow,
                                        onUnblockClick = { device ->
                                            viewModel.requestConfirmAction(PendingConfirmAction.UnblockBlockedDevice(device))
                                        }
                                    )
                                    AppTab.ADVANCED -> AdvancedSettingsScreen(
                                        client = viewModel.hiLinkClient,
                                        devices = uiState.snapshot.connectedDevices,
                                        blockedDevices = uiState.snapshot.blockedDevices,
                                        traffic = uiState.snapshot.traffic,
                                        status = uiState.snapshot.status
                                    )
                                    AppTab.ORANGE -> OrangeAccountScreen(
                                        uiState = uiState,
                                        onSaveFeatureSettings = viewModel::saveFeatureSettings,
                                        onFetchSms = viewModel::fetchSmsInbox,
                                        onRefreshDevices = viewModel::refreshNow,
                                        onFetchGuestWifi = viewModel::fetchGuestWifi,
                                        onSetGuestWifiEnabled = viewModel::setGuestWifiEnabled,
                                        onBack = { viewModel.selectTab(AppTab.DASHBOARD) }
                                    )
                                }
                            }
                        }
                    }

                    if (useRail) {
                        Scaffold(
                            containerColor = MaterialTheme.colorScheme.background,
                            contentWindowInsets = WindowInsets.safeDrawing
                        ) { innerPadding ->
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                            ) {
                                NavigationRail(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                ) {
                                    Destinations.forEach { dest ->
                                        val selected = uiState.activeTab == dest.tab
                                        NavigationRailItem(
                                            selected = selected,
                                            onClick = { viewModel.selectTab(dest.tab) },
                                            icon = {
                                                NavIconWithBadge(
                                                    dest = dest,
                                                    selected = selected,
                                                    connectedCount = connectedCount,
                                                    blockedCount = blockedCount
                                                )
                                            },
                                            label = { Text(stringResource(dest.labelRes)) },
                                            colors = NavigationRailItemDefaults.colors(
                                                selectedIconColor = OrangeBright,
                                                selectedTextColor = OrangeBright,
                                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                            ),
                                            modifier = Modifier.testTag(dest.testTag)
                                        )
                                    }
                                }
                                contentArea(Modifier.weight(1f))
                            }
                        }
                    } else {
                        Scaffold(
                            containerColor = MaterialTheme.colorScheme.background,
                            contentWindowInsets = WindowInsets.safeDrawing,
                            bottomBar = {
                                NavigationBar(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                ) {
                                    Destinations.forEach { dest ->
                                        val selected = uiState.activeTab == dest.tab
                                        NavigationBarItem(
                                            selected = selected,
                                            onClick = { viewModel.selectTab(dest.tab) },
                                            icon = {
                                                NavIconWithBadge(
                                                    dest = dest,
                                                    selected = selected,
                                                    connectedCount = connectedCount,
                                                    blockedCount = blockedCount
                                                )
                                            },
                                            label = { Text(stringResource(dest.labelRes)) },
                                            colors = NavigationBarItemDefaults.colors(
                                                selectedIconColor = OrangeBright,
                                                selectedTextColor = OrangeBright,
                                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                            ),
                                            modifier = Modifier.testTag(dest.testTag)
                                        )
                                    }
                                }
                            }
                        ) { innerPadding ->
                            contentArea(Modifier.padding(innerPadding))
                        }
                    }
                }
            }

            // Floating Arabic feedback banner (respects status bar insets)
            FlyboxFeedbackBanner(
                banner = uiState.feedbackBanner,
                onDismiss = viewModel::dismissBanner,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .widthIn(max = 560.dp)
            )

            // Global confirmation dialog for block / unblock / delete credentials
            ConfirmActionDialog(
                action = uiState.pendingConfirm,
                onConfirm = viewModel::executePendingConfirmAction,
                onDismiss = viewModel::dismissConfirmAction
            )

            // Local data plan & renewal day settings dialog
            DataPlanSettingsDialog(
                visible = uiState.showPlanSettingsDialog,
                initialQuotaGb = uiState.dataPlan.quotaGb,
                initialRenewalDay = uiState.dataPlan.renewalDay,
                errorMessage = uiState.planSettingsError,
                onSave = viewModel::saveDataPlan,
                onClear = viewModel::clearDataPlan,
                onDismiss = viewModel::dismissPlanSettings
            )
        }
    }
}

@Composable
private fun NavIconWithBadge(
    dest: NavDestination,
    selected: Boolean,
    connectedCount: Int,
    blockedCount: Int
) {
    val icon = if (selected) dest.selectedIcon else dest.unselectedIcon
    val count = when (dest.tab) {
        AppTab.DEVICES -> connectedCount
        AppTab.BLOCKED -> blockedCount
        AppTab.DASHBOARD, AppTab.ORANGE, AppTab.ADVANCED -> 0
    }
    if (count > 0) {
        BadgedBox(
            badge = {
                Badge(
                    containerColor = if (dest.tab == AppTab.BLOCKED) DangerCoral else OrangePrimary
                ) {
                    Text(count.toString())
                }
            }
        ) {
            Icon(imageVector = icon, contentDescription = stringResource(dest.labelRes))
        }
    } else {
        Icon(imageVector = icon, contentDescription = stringResource(dest.labelRes))
    }
}
