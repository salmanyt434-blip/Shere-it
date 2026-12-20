package com.example.ui.components

import android.content.Context
import android.util.DisplayMetrics
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.example.ui.theme.LocalBeamDropColors
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView

/** Official Google AdMob TEST Adaptive Banner Ad Unit ID. Never use live IDs in development. */
private const val TEST_BANNER_AD_UNIT_ID = "ca-app-pub-3940256099942544/9214589741"

@Composable
fun AdBannerContainer(
    isAdFree: Boolean,
    modifier: Modifier = Modifier
) {
    if (isAdFree) {
        Box(modifier = modifier.navigationBarsPadding())
        return
    }
    val colors = LocalBeamDropColors.current
    val context = LocalContext.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.adSurface)
            .navigationBarsPadding()
            .testTag("ad_banner_container")
    ) {
        HorizontalDivider(
            thickness = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 6.dp)
                .heightIn(min = 52.dp),
            contentAlignment = Alignment.Center
        ) {
            AdaptiveAdMobBanner(context = context)
        }
    }
}

@Composable
private fun AdaptiveAdMobBanner(context: Context) {
    val adView = remember(context) {
        runCatching {
            AdView(context).apply {
                adUnitId = TEST_BANNER_AD_UNIT_ID
                setAdSize(computeAdaptiveBannerSize(context))
                loadAd(AdRequest.Builder().build())
            }
        }.getOrNull()
    }

    DisposableEffect(adView) {
        onDispose {
            runCatching { adView?.destroy() }
        }
    }

    if (adView != null) {
        AndroidView(
            factory = { adView },
            modifier = Modifier.fillMaxWidth()
        )
    } else {
        Text(
            text = stringResource(R.string.ad_label_placeholder),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 16.dp)
        )
    }
}

private fun computeAdaptiveBannerSize(context: Context): AdSize {
    val metrics: DisplayMetrics = context.resources.displayMetrics
    val adWidthPx = metrics.widthPixels.toFloat()
    val adWidthDp = (adWidthPx / metrics.density).toInt().coerceAtLeast(320)
    return AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(context, adWidthDp)
}
