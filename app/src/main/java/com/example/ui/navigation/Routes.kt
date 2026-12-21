package com.example.ui.navigation

import kotlinx.serialization.Serializable

@Serializable data object SplashRoute
@Serializable data class ProfileSetupRoute(val isEditing: Boolean = false)
@Serializable data object HomeRoute
@Serializable data object SendSelectRoute
@Serializable data object SendReviewRoute
@Serializable data object DeviceDiscoveryRoute
@Serializable data object ReceiveRoute
@Serializable data object TransferProgressRoute
@Serializable data object TransferCompleteRoute
@Serializable data object HistoryRoute
@Serializable data class HistoryDetailRoute(val sessionId: String)
@Serializable data object SettingsRoute
@Serializable data object RemoveAdsRoute
@Serializable data object QrDisplayRoute
@Serializable data object QrScannerRoute
