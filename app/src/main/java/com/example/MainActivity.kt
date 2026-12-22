package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.transfer.model.TransferState
import com.example.ui.BeamDropViewModel
import com.example.ui.components.IncomingTransferDialog
import com.example.ui.navigation.DeviceDiscoveryRoute
import com.example.ui.navigation.HistoryDetailRoute
import com.example.ui.navigation.HistoryRoute
import com.example.ui.navigation.HomeRoute
import com.example.ui.navigation.ProfileSetupRoute
import com.example.ui.navigation.QrDisplayRoute
import com.example.ui.navigation.QrScannerRoute
import com.example.ui.navigation.ReceiveRoute
import com.example.ui.navigation.RemoveAdsRoute
import com.example.ui.navigation.SendReviewRoute
import com.example.ui.navigation.SendSelectRoute
import com.example.ui.navigation.SettingsRoute
import com.example.ui.navigation.SplashRoute
import com.example.ui.navigation.TransferCompleteRoute
import com.example.ui.navigation.TransferProgressRoute
import com.example.ui.screens.DeviceDiscoveryScreen
import com.example.ui.screens.HistoryDetailScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.ProfileSetupScreen
import com.example.ui.screens.QrDisplayScreen
import com.example.ui.screens.QrScannerScreen
import com.example.ui.screens.ReceiveScreen
import com.example.ui.screens.RemoveAdsScreen
import com.example.ui.screens.SendReviewScreen
import com.example.ui.screens.SendSelectScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SplashScreen
import com.example.ui.screens.TransferCompleteScreen
import com.example.ui.screens.TransferProgressScreen
import com.example.ui.theme.BeamDropTheme

class MainActivity : ComponentActivity() {
    private val viewModel: BeamDropViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val prefs by viewModel.preferences.collectAsStateWithLifecycle()
            val prefsLoaded by viewModel.preferencesLoaded.collectAsStateWithLifecycle()
            val billingState by viewModel.billingState.collectAsStateWithLifecycle()
            val selectedFiles by viewModel.selectedFiles.collectAsStateWithLifecycle()
            val isInspecting by viewModel.isInspectingFiles.collectAsStateWithLifecycle()
            val discoveredDevices by viewModel.discoveredDevices.collectAsStateWithLifecycle()
            val isDiscovering by viewModel.isDiscovering.collectAsStateWithLifecycle()
            val isAdvertising by viewModel.isAdvertising.collectAsStateWithLifecycle()
            val discoveryError by viewModel.discoveryError.collectAsStateWithLifecycle()
            val incomingRequest by viewModel.incomingRequest.collectAsStateWithLifecycle()
            val activeTransfer by viewModel.activeTransfer.collectAsStateWithLifecycle()
            val expectedQr by viewModel.expectedQrPairing.collectAsStateWithLifecycle()
            val currentQrSession by viewModel.currentQrSession.collectAsStateWithLifecycle()
            val currentQrBitmap by viewModel.currentQrBitmap.collectAsStateWithLifecycle()
            val qrScanStatus by viewModel.qrScanStatus.collectAsStateWithLifecycle()
            val historySessions by viewModel.historySessions.collectAsStateWithLifecycle()

            BeamDropTheme(themeMode = prefs.themeMode) {
                val navController = rememberNavController()

                // Auto-navigate to TransferComplete when an active transfer genuinely finishes
                LaunchedEffect(activeTransfer.state) {
                    when (activeTransfer.state) {
                        TransferState.COMPLETED -> {
                            if (navController.currentDestination?.route?.contains("TransferCompleteRoute") == false) {
                                navController.navigate(TransferCompleteRoute) {
                                    popUpTo(TransferProgressRoute) { inclusive = true }
                                }
                            }
                        }
                        TransferState.CONNECTING,
                        TransferState.ACCEPTED,
                        TransferState.TRANSFERRING -> {
                            if (navController.currentDestination?.route?.contains("TransferProgressRoute") == false &&
                                navController.currentDestination?.route?.contains("ReceiveRoute") == true
                            ) {
                                navController.navigate(TransferProgressRoute)
                            }
                        }
                        else -> Unit
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = SplashRoute
                ) {
                    composable<SplashRoute> {
                        SplashScreen(
                            preferencesLoaded = prefsLoaded,
                            profileCompleted = prefs.profileCompleted,
                            onNavigateNext = { hasProfile ->
                                val dest: Any = if (hasProfile) HomeRoute else ProfileSetupRoute(isEditing = false)
                                navController.navigate(dest) {
                                    popUpTo(SplashRoute) { inclusive = true }
                                }
                            }
                        )
                    }

                    composable<ProfileSetupRoute> { entry ->
                        val args = entry.toRoute<ProfileSetupRoute>()
                        ProfileSetupScreen(
                            initialName = prefs.deviceName,
                            initialAvatarId = prefs.avatarId,
                            isEditing = args.isEditing,
                            onSave = { name, avatarId ->
                                viewModel.saveProfile(name, avatarId) {
                                    if (args.isEditing) {
                                        navController.popBackStack()
                                    } else {
                                        navController.navigate(HomeRoute) {
                                            popUpTo(ProfileSetupRoute(isEditing = false)) { inclusive = true }
                                        }
                                    }
                                }
                            },
                            onBack = if (args.isEditing) ({ navController.popBackStack() }) else null
                        )
                    }

                    composable<HomeRoute> {
                        HomeScreen(
                            preferences = prefs,
                            isAdvertising = isAdvertising,
                            onSendClick = { navController.navigate(SendSelectRoute) },
                            onReceiveClick = { navController.navigate(ReceiveRoute) },
                            onHistoryClick = { navController.navigate(HistoryRoute) },
                            onSettingsClick = { navController.navigate(SettingsRoute) },
                            onRemoveAdsClick = { navController.navigate(RemoveAdsRoute) },
                            onProfileClick = { navController.navigate(ProfileSetupRoute(isEditing = true)) }
                        )
                    }

                    composable<SendSelectRoute> {
                        SendSelectScreen(
                            selectedCount = selectedFiles.size,
                            isInspecting = isInspecting,
                            onUrisPicked = { uris ->
                                viewModel.addSelectedUris(uris) {
                                    navController.navigate(SendReviewRoute)
                                }
                            },
                            onReviewSelected = { navController.navigate(SendReviewRoute) },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<SendReviewRoute> {
                        SendReviewScreen(
                            files = selectedFiles,
                            onAddMoreUris = { uris -> viewModel.addSelectedUris(uris) },
                            onRemoveFile = { id -> viewModel.removeSelectedFile(id) },
                            onContinue = { navController.navigate(DeviceDiscoveryRoute) },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<DeviceDiscoveryRoute> {
                        DeviceDiscoveryScreen(
                            fileCount = selectedFiles.size,
                            totalBytes = selectedFiles.sumOf { it.sizeBytes.coerceAtLeast(0L) },
                            discoveredDevices = discoveredDevices,
                            isDiscovering = isDiscovering,
                            discoveryError = discoveryError,
                            expectedQr = expectedQr,
                            onStartDiscovery = { viewModel.startDiscovery(expectedQr) },
                            onStopDiscovery = { viewModel.stopDiscovery() },
                            onDeviceSelected = { device ->
                                viewModel.sendSelectedFilesTo(device)
                                navController.navigate(TransferProgressRoute)
                            },
                            onScanQrClick = { navController.navigate(QrScannerRoute) },
                            onBack = {
                                viewModel.clearExpectedQr()
                                navController.popBackStack()
                            }
                        )
                    }

                    composable<ReceiveRoute> {
                        ReceiveScreen(
                            preferences = prefs,
                            isAdvertising = isAdvertising,
                            errorMessage = discoveryError,
                            onStartReceiving = { viewModel.startReceiving(withQrSession = false) },
                            onStopReceiving = { viewModel.stopReceiving() },
                            onShowQrClick = { navController.navigate(QrDisplayRoute) },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<QrDisplayRoute> {
                        QrDisplayScreen(
                            deviceName = prefs.deviceName,
                            avatarId = prefs.avatarId,
                            session = currentQrSession,
                            bitmap = currentQrBitmap,
                            onRefresh = { viewModel.refreshQrSession() },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<QrScannerRoute> {
                        QrScannerScreen(
                            scanStatusMessage = qrScanStatus,
                            onClearStatus = { viewModel.clearQrScanStatus() },
                            onQrDecoded = { raw ->
                                viewModel.handleQrScanned(raw) {
                                    navController.popBackStack()
                                }
                            },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<TransferProgressRoute> {
                        TransferProgressScreen(
                            snapshot = activeTransfer,
                            onCancel = { viewModel.cancelActiveTransfer() },
                            onRetryFailed = { viewModel.retryFailedItems() },
                            onDone = {
                                viewModel.resetTransferState()
                                navController.navigate(HomeRoute) {
                                    popUpTo(HomeRoute) { inclusive = true }
                                }
                            }
                        )
                    }

                    composable<TransferCompleteRoute> {
                        TransferCompleteScreen(
                            snapshot = activeTransfer,
                            isAdFree = prefs.isAdFree,
                            onDone = {
                                viewModel.resetTransferAndSelection()
                                navController.navigate(HomeRoute) {
                                    popUpTo(HomeRoute) { inclusive = true }
                                }
                            }
                        )
                    }

                    composable<HistoryRoute> {
                        HistoryScreen(
                            sessions = historySessions,
                            isAdFree = prefs.isAdFree,
                            onSessionClick = { id -> navController.navigate(HistoryDetailRoute(id)) },
                            onDeleteSession = { id -> viewModel.deleteHistorySession(id) },
                            onClearAll = { viewModel.clearAllHistory() },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<HistoryDetailRoute> { entry ->
                        val args = entry.toRoute<HistoryDetailRoute>()
                        val session by viewModel.observeHistorySession(args.sessionId)
                            .collectAsStateWithLifecycle(initialValue = null)
                        val items by viewModel.observeHistoryItems(args.sessionId)
                            .collectAsStateWithLifecycle(initialValue = emptyList())
                        HistoryDetailScreen(
                            session = session,
                            items = items,
                            onDeleteSession = { viewModel.deleteHistorySession(args.sessionId) },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<SettingsRoute> {
                        SettingsScreen(
                            preferences = prefs,
                            onEditProfile = { navController.navigate(ProfileSetupRoute(isEditing = true)) },
                            onThemeChange = { viewModel.setThemeMode(it) },
                            onVisibilityChange = { viewModel.setDeviceVisibility(it) },
                            onNotificationsToggle = { viewModel.setNotificationsEnabled(it) },
                            onReceiveFolderPicked = { uri, label -> viewModel.setReceiveFolder(uri, label) },
                            onClearHistory = { viewModel.clearAllHistory() },
                            onRemoveAdsClick = { navController.navigate(RemoveAdsRoute) },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<RemoveAdsRoute> {
                        RemoveAdsScreen(
                            billingState = billingState,
                            onPurchaseClick = { viewModel.purchaseRemoveAds(this@MainActivity) },
                            onRestoreClick = { viewModel.restorePurchases() },
                            onBack = { navController.popBackStack() }
                        )
                    }
                }

                // Global manual incoming transfer request dialog (NEVER auto-accepts)
                incomingRequest?.let { req ->
                    IncomingTransferDialog(
                        request = req,
                        onAccept = {
                            viewModel.acceptIncomingTransfer()
                            navController.navigate(TransferProgressRoute)
                        },
                        onDecline = { viewModel.declineIncomingTransfer() }
                    )
                }
            }
        }
    }
}
