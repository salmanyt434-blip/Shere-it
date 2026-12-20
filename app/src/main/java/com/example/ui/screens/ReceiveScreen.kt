package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.preferences.UserPreferences
import com.example.transfer.PermissionHelper
import com.example.ui.components.BeamTopBar
import com.example.ui.components.PermissionRecoveryCard
import com.example.ui.components.PulsingRadarIndicator
import com.example.ui.components.UserAvatar
import com.example.ui.theme.LocalBeamDropColors

@Composable
fun ReceiveScreen(
    preferences: UserPreferences,
    isAdvertising: Boolean,
    errorMessage: String?,
    onStartReceiving: () -> Unit,
    onStopReceiving: () -> Unit,
    onShowQrClick: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val extraColors = LocalBeamDropColors.current
    var hasPermissions by remember { mutableStateOf(PermissionHelper.hasNearbyPermissions(context)) }

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasPermissions = results.values.all { it }
        if (hasPermissions) onStartReceiving()
    }

    LaunchedEffect(hasPermissions) {
        if (hasPermissions) {
            onStartReceiving()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            // Keep advertising alive only if user stays on Receive/QR screens; handled by ViewModel navigation
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            BeamTopBar(
                title = stringResource(R.string.receive_title),
                onBack = {
                    onStopReceiving()
                    onBack()
                }
            )
        },
        bottomBar = {
            if (hasPermissions) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 2.dp,
                    modifier = Modifier.navigationBarsPadding()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onShowQrClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 560.dp)
                                .height(52.dp)
                                .testTag("show_qr_button"),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = extraColors.receiveAccent)
                        ) {
                            Icon(Icons.Rounded.QrCode2, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.action_show_qr))
                        }
                        OutlinedButton(
                            onClick = {
                                onStopReceiving()
                                onBack()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 560.dp)
                                .height(50.dp)
                                .testTag("stop_receiving_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Rounded.Stop, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.action_stop_receiving))
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp)
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (!hasPermissions) {
                    PermissionRecoveryCard(
                        title = stringResource(R.string.perm_receive_title),
                        description = stringResource(R.string.perm_receive_desc),
                        grantLabel = stringResource(R.string.action_allow_nearby),
                        onRequestPermission = {
                            val list = PermissionHelper.requiredNearbyPermissions().toMutableList()
                            PermissionHelper.optionalNotificationPermission()?.let { list += it }
                            permLauncher.launch(list.toTypedArray())
                        }
                    )
                } else {
                    Surface(
                        shape = CircleShape,
                        color = extraColors.receiveContainer,
                        border = BorderStroke(1.dp, extraColors.receiveAccent.copy(alpha = 0.35f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .background(extraColors.receiveAccent, CircleShape)
                            )
                            Text(
                                text = stringResource(
                                    if (isAdvertising) R.string.receive_visible_status
                                    else R.string.receive_starting_status
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = extraColors.onReceiveContainer
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(28.dp))

                    PulsingRadarIndicator(
                        accentColor = extraColors.receiveAccent,
                        centerContent = {
                            UserAvatar(avatarId = preferences.avatarId, size = 78.dp, selected = true)
                        }
                    )

                    Spacer(modifier = Modifier.height(22.dp))

                    Text(
                        text = preferences.deviceName,
                        style = MaterialTheme.typography.headlineMedium,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.receive_hint, preferences.receiveFolderLabel),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )

                    if (!errorMessage.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(20.dp))
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(14.dp),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }
    }
}
