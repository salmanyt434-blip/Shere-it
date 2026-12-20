package com.example.ui.screens

import android.app.Activity
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.transfer.model.ActiveTransferSnapshot
import com.example.transfer.model.TransferDirection
import com.example.transfer.model.TransferItemProgress
import com.example.transfer.model.TransferState
import com.example.ui.components.BeamTopBar
import com.example.ui.components.UserAvatar
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.LocalBeamDropColors
import com.example.util.Formatters

@Composable
fun TransferProgressScreen(
    snapshot: ActiveTransferSnapshot,
    onCancel: () -> Unit,
    onRetryFailed: () -> Unit,
    onDone: () -> Unit
) {
    val extraColors = LocalBeamDropColors.current
    val context = LocalContext.current
    val accent = if (snapshot.direction == TransferDirection.SENT) {
        extraColors.sendAccent
    } else extraColors.receiveAccent

    // Keep screen awake during active real transfers
    DisposableEffect(Unit) {
        val window = (context as? Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    val isTerminal = snapshot.state in setOf(
        TransferState.CANCELLED,
        TransferState.FAILED,
        TransferState.CONNECTION_LOST,
        TransferState.STORAGE_ERROR,
        TransferState.PERMISSION_ERROR
    )

    val percent = (snapshot.overallFraction * 100f).toInt().coerceIn(0, 100)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            BeamTopBar(
                title = stringResource(
                    if (snapshot.direction == TransferDirection.SENT) R.string.transfer_sending_title
                    else R.string.transfer_receiving_title
                ),
                onBack = if (isTerminal) onDone else onCancel
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp,
                modifier = Modifier.navigationBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (isTerminal) {
                        if (snapshot.failedCount > 0 && snapshot.direction == TransferDirection.SENT) {
                            OutlinedButton(
                                onClick = onRetryFailed,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(52.dp)
                                    .testTag("retry_transfer_button"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.action_retry))
                            }
                        }
                        Button(
                            onClick = onDone,
                            modifier = Modifier
                                .weight(1f)
                                .height(52.dp)
                                .testTag("transfer_done_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text(stringResource(R.string.action_done))
                        }
                    } else {
                        OutlinedButton(
                            onClick = onCancel,
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 560.dp)
                                .height(52.dp)
                                .testTag("cancel_transfer_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text(stringResource(R.string.action_cancel))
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
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 560.dp)
                    .padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Peer header card
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            UserAvatar(avatarId = snapshot.peerAvatarId, size = 48.dp)
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = snapshot.peerName.ifBlank { "Nearby device" },
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = stateLabel(snapshot.state),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isTerminal) MaterialTheme.colorScheme.error else accent
                                )
                            }
                            if (snapshot.state == TransferState.TRANSFERRING) {
                                Text(
                                    text = "$percent%",
                                    fontFamily = JetBrainsMono,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 20.sp,
                                    color = accent
                                )
                            }
                        }

                        // Real auth verification code while waiting for receiver acceptance
                        if (!snapshot.authDigits.isNullOrBlank() &&
                            (snapshot.state == TransferState.CONNECTING ||
                                snapshot.state == TransferState.AUTHENTICATING ||
                                snapshot.state == TransferState.WAITING_FOR_ACCEPT)
                        ) {
                            Spacer(modifier = Modifier.height(18.dp))
                            Text(
                                text = stringResource(R.string.verification_code_label),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = snapshot.authDigits,
                                fontFamily = JetBrainsMono,
                                fontWeight = FontWeight.Bold,
                                fontSize = 24.sp,
                                letterSpacing = 6.sp,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .background(
                                        MaterialTheme.colorScheme.primaryContainer,
                                        RoundedCornerShape(12.dp)
                                    )
                                    .padding(horizontal = 20.dp, vertical = 8.dp)
                            )
                        }

                        if (!snapshot.errorMessage.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(14.dp))
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = snapshot.errorMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(18.dp))

                        // Overall progress bar
                        if (snapshot.state == TransferState.CONNECTING ||
                            snapshot.state == TransferState.WAITING_FOR_ACCEPT
                        ) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                                color = accent
                            )
                        } else {
                            LinearProgressIndicator(
                                progress = { snapshot.overallFraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                                color = accent
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        // Real metrics row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            MetricColumn(
                                label = stringResource(R.string.metric_transferred),
                                value = "${Formatters.bytes(snapshot.totalBytesTransferred)} / ${Formatters.bytes(snapshot.totalBytes)}"
                            )
                            MetricColumn(
                                label = stringResource(R.string.metric_speed),
                                value = Formatters.speed(snapshot.speedBytesPerSec),
                                alignment = Alignment.CenterHorizontally
                            )
                            MetricColumn(
                                label = stringResource(R.string.metric_eta),
                                value = Formatters.eta(snapshot.remainingBytes, snapshot.speedBytesPerSec),
                                alignment = Alignment.End
                            )
                        }

                        if (snapshot.currentFileName.isNotBlank() && snapshot.state == TransferState.TRANSFERRING) {
                            Spacer(modifier = Modifier.height(16.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = snapshot.currentFileName,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "${(snapshot.currentFileFraction * 100).toInt()}%",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = JetBrainsMono,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { snapshot.currentFileFraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                                color = accent.copy(alpha = 0.75f)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.transfer_queue_heading),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = "${snapshot.completedCount} done · ${snapshot.remainingCount} remaining",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(snapshot.items, key = { it.fileId }) { item ->
                        TransferQueueRow(item = item)
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricColumn(
    label: String,
    value: String,
    alignment: Alignment.Horizontal = Alignment.Start
) {
    Column(horizontalAlignment = alignment) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            fontFamily = JetBrainsMono,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun TransferQueueRow(item: TransferItemProgress) {
    val extraColors = LocalBeamDropColors.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when (item.status) {
                TransferState.COMPLETED -> Icon(
                    Icons.Rounded.CheckCircle,
                    contentDescription = "Completed",
                    tint = extraColors.success,
                    modifier = Modifier.size(22.dp)
                )
                TransferState.TRANSFERRING -> CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.5.dp
                )
                TransferState.FAILED,
                TransferState.STORAGE_ERROR,
                TransferState.PERMISSION_ERROR -> Icon(
                    Icons.Rounded.ErrorOutline,
                    contentDescription = "Failed",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(22.dp)
                )
                else -> Icon(
                    Icons.Rounded.HourglassEmpty,
                    contentDescription = "Queued",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = item.errorMessage ?: "${Formatters.bytes(item.bytesTransferred)} / ${Formatters.bytes(item.sizeBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (item.errorMessage != null) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun stateLabel(state: TransferState): String = when (state) {
    TransferState.CONNECTING -> "Connecting…"
    TransferState.AUTHENTICATING -> "Verifying…"
    TransferState.WAITING_FOR_ACCEPT -> "Waiting for recipient to accept…"
    TransferState.ACCEPTED -> "Accepted · preparing…"
    TransferState.TRANSFERRING -> "Transferring…"
    TransferState.RETRYING -> "Retrying failed files…"
    TransferState.COMPLETED -> "Completed"
    TransferState.CANCELLED -> "Cancelled"
    TransferState.CONNECTION_LOST -> "Connection lost"
    TransferState.STORAGE_ERROR -> "Insufficient storage"
    TransferState.PERMISSION_ERROR -> "Permission error"
    TransferState.FAILED -> "Transfer failed"
    else -> "Ready"
}
