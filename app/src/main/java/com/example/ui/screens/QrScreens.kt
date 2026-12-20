package com.example.ui.screens

import android.Manifest
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.transfer.PermissionHelper
import com.example.transfer.qr.QrPairingManager
import com.example.transfer.qr.QrPairingSession
import com.example.ui.components.BeamTopBar
import com.example.ui.components.PermissionRecoveryCard
import com.example.ui.components.UserAvatar
import com.example.ui.theme.JetBrainsMono
import kotlinx.coroutines.delay
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun QrDisplayScreen(
    deviceName: String,
    avatarId: Int,
    session: QrPairingSession?,
    bitmap: Bitmap?,
    onRefresh: () -> Unit,
    onBack: () -> Unit
) {
    var remainingSeconds by remember(session) {
        mutableIntStateOf(session?.remainingSeconds() ?: 0)
    }

    LaunchedEffect(Unit) {
        if (session == null) onRefresh()
    }

    LaunchedEffect(session) {
        if (session == null) return@LaunchedEffect
        while (true) {
            val left = session.remainingSeconds()
            remainingSeconds = left
            if (left <= 0) break
            delay(1000L)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            BeamTopBar(
                title = stringResource(R.string.qr_display_title),
                onBack = onBack
            )
        },
        bottomBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                OutlinedButton(
                    onClick = onRefresh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 520.dp)
                        .height(52.dp)
                        .testTag("refresh_qr_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.action_refresh_qr))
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
                    .widthIn(max = 460.dp)
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    UserAvatar(avatarId = avatarId, size = 38.dp)
                    Text(
                        text = deviceName,
                        style = MaterialTheme.typography.titleLarge
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.qr_display_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(24.dp))

                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = Color.White,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth(0.86f)
                        .aspectRatio(1f)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(18.dp)
                    ) {
                        when {
                            remainingSeconds <= 0 && session != null -> {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = stringResource(R.string.qr_expired_label),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = Color(0xFF101828)
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Button(onClick = onRefresh, shape = RoundedCornerShape(12.dp)) {
                                        Text(stringResource(R.string.action_refresh_qr))
                                    }
                                }
                            }
                            bitmap != null -> {
                                Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription = stringResource(R.string.qr_display_title),
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            else -> CircularProgressIndicator()
                        }
                    }
                }

                if (session != null && remainingSeconds > 0) {
                    Spacer(modifier = Modifier.height(20.dp))
                    Text(
                        text = session.pairingCode,
                        fontFamily = JetBrainsMono,
                        fontWeight = FontWeight.Bold,
                        fontSize = 22.sp,
                        letterSpacing = 5.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.qr_expires_in, remainingSeconds),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
fun QrScannerScreen(
    scanStatusMessage: String?,
    onClearStatus: () -> Unit,
    onQrDecoded: (String) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasCamera by remember { mutableStateOf(PermissionHelper.hasCameraPermission(context)) }
    val handlingScan = remember { AtomicBoolean(false) }

    val cameraPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCamera = granted
    }

    LaunchedEffect(scanStatusMessage) {
        if (scanStatusMessage != null) {
            delay(2500L)
            handlingScan.set(false)
        }
    }

    DisposableEffect(Unit) {
        onDispose { onClearStatus() }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            BeamTopBar(
                title = stringResource(R.string.qr_scan_title),
                onBack = onBack
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding(),
            contentAlignment = Alignment.Center
        ) {
            if (!hasCamera) {
                Box(modifier = Modifier.padding(24.dp)) {
                    PermissionRecoveryCard(
                        title = stringResource(R.string.perm_camera_title),
                        description = stringResource(R.string.perm_camera_desc),
                        grantLabel = stringResource(R.string.action_allow_camera),
                        onRequestPermission = { cameraPermLauncher.launch(Manifest.permission.CAMERA) }
                    )
                }
            } else {
                val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
                DisposableEffect(Unit) {
                    onDispose { cameraExecutor.shutdown() }
                }

                AndroidView(
                    factory = { ctx ->
                        val previewView = PreviewView(ctx)
                        val providerFuture = ProcessCameraProvider.getInstance(ctx)
                        providerFuture.addListener({
                            val provider = runCatching { providerFuture.get() }.getOrNull() ?: return@addListener
                            val preview = Preview.Builder().build().also {
                                it.surfaceProvider = previewView.surfaceProvider
                            }
                            val analysis = ImageAnalysis.Builder()
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                                .also { imageAnalysis ->
                                    imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
                                        try {
                                            if (handlingScan.get()) return@setAnalyzer
                                            val plane = imageProxy.planes.firstOrNull() ?: return@setAnalyzer
                                            val buffer = plane.buffer
                                            val data = ByteArray(buffer.remaining())
                                            buffer.get(data)
                                            val decoded = QrPairingManager.decodeFromYuv(
                                                yData = data,
                                                width = imageProxy.width,
                                                height = imageProxy.height
                                            )
                                            if (!decoded.isNullOrBlank() && handlingScan.compareAndSet(false, true)) {
                                                ContextCompat.getMainExecutor(ctx).execute {
                                                    onQrDecoded(decoded)
                                                }
                                            }
                                        } finally {
                                            imageProxy.close()
                                        }
                                    }
                                }
                            runCatching {
                                provider.unbindAll()
                                provider.bindToLifecycle(
                                    lifecycleOwner,
                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                    preview,
                                    analysis
                                )
                            }
                        }, ContextCompat.getMainExecutor(ctx))
                        previewView
                    },
                    modifier = Modifier.fillMaxSize()
                )

                // Clean viewfinder overlay
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(24.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(240.dp)
                            .clip(RoundedCornerShape(28.dp))
                            .border(3.dp, Color.White.copy(alpha = 0.9f), RoundedCornerShape(28.dp))
                    )
                    Spacer(modifier = Modifier.height(22.dp))
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (scanStatusMessage != null) MaterialTheme.colorScheme.errorContainer
                        else Color.Black.copy(alpha = 0.65f)
                    ) {
                        Text(
                            text = scanStatusMessage ?: stringResource(R.string.qr_scan_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (scanStatusMessage != null) MaterialTheme.colorScheme.onErrorContainer
                            else Color.White,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        }
    }
}
