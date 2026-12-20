package com.example.ui.components

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.RatingBar
import android.widget.TextView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdLoader
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.nativead.AdChoicesView
import com.google.android.gms.ads.nativead.MediaView
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdOptions
import com.google.android.gms.ads.nativead.NativeAdView

/** Official Google AdMob TEST Native Advanced Ad Unit ID. Never use live IDs in development. */
private const val TEST_NATIVE_AD_UNIT_ID = "ca-app-pub-3940256099942544/2247696110"

/**
 * Policy-compliant Google AdMob Native Advanced Ad Card styled to match BeamDrop's
 * Light and Dark Material 3 theme.
 *
 * - Clearly displays the mandatory "Ad" badge and Google AdChoicesView.
 * - Registers all real asset views on NativeAdView.
 * - Completely hidden for verified ad-free users.
 * - Releases the loaded NativeAd on dispose to avoid memory leaks.
 */
@Composable
fun NativeAdCard(
    isAdFree: Boolean,
    showMedia: Boolean = false,
    modifier: Modifier = Modifier
) {
    if (isAdFree) return

    val context = LocalContext.current
    var nativeAd by remember { mutableStateOf<NativeAd?>(null) }
    val headlineColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val secondaryColor = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()

    DisposableEffect(context) {
        var isDisposed = false
        var loadedAd: NativeAd? = null

        runCatching {
            val loader = AdLoader.Builder(context.applicationContext, TEST_NATIVE_AD_UNIT_ID)
                .forNativeAd { ad ->
                    if (isDisposed) {
                        ad.destroy()
                    } else {
                        loadedAd?.destroy()
                        loadedAd = ad
                        nativeAd = ad
                    }
                }
                .withAdListener(object : AdListener() {
                    override fun onAdFailedToLoad(error: LoadAdError) {
                        if (!isDisposed) nativeAd = null
                    }
                })
                .withNativeAdOptions(
                    NativeAdOptions.Builder()
                        .setAdChoicesPlacement(NativeAdOptions.ADCHOICES_TOP_RIGHT)
                        .build()
                )
                .build()

            loader.loadAd(AdRequest.Builder().build())
        }

        onDispose {
            isDisposed = true
            runCatching { loadedAd?.destroy() }
            nativeAd = null
        }
    }

    val currentAd = nativeAd ?: return

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        tonalElevation = 1.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("native_ad_card")
    ) {
        AndroidView(
            modifier = Modifier.fillMaxWidth(),
            factory = { ctx ->
                inflateNativeAdView(ctx)
            },
            update = { adView ->
                populateNativeAdView(
                    adView = adView,
                    nativeAd = currentAd,
                    showMedia = showMedia,
                    headlineColor = headlineColor,
                    secondaryColor = secondaryColor
                )
            }
        )
    }
}

private fun inflateNativeAdView(context: Context): NativeAdView {
    return LayoutInflater.from(context)
        .inflate(R.layout.view_native_ad, null, false) as NativeAdView
}

private fun populateNativeAdView(
    adView: NativeAdView,
    nativeAd: NativeAd,
    showMedia: Boolean,
    headlineColor: Int,
    secondaryColor: Int
) {
    val adChoicesView = adView.findViewById<AdChoicesView>(R.id.ad_choices_view)
    val headlineView = adView.findViewById<TextView>(R.id.ad_headline)
    val bodyView = adView.findViewById<TextView>(R.id.ad_body)
    val advertiserView = adView.findViewById<TextView>(R.id.ad_advertiser)
    val iconView = adView.findViewById<ImageView>(R.id.ad_app_icon)
    val mediaView = adView.findViewById<MediaView>(R.id.ad_media)
    val starsView = adView.findViewById<RatingBar>(R.id.ad_stars)
    val ctaView = adView.findViewById<Button>(R.id.ad_call_to_action)

    adView.adChoicesView = adChoicesView
    adView.headlineView = headlineView
    adView.bodyView = bodyView
    adView.advertiserView = advertiserView
    adView.iconView = iconView
    adView.mediaView = mediaView
    adView.starRatingView = starsView
    adView.callToActionView = ctaView

    headlineView.text = nativeAd.headline.orEmpty()
    headlineView.setTextColor(headlineColor)

    if (!nativeAd.body.isNullOrBlank()) {
        bodyView.visibility = View.VISIBLE
        bodyView.text = nativeAd.body
        bodyView.setTextColor(secondaryColor)
    } else {
        bodyView.visibility = View.GONE
    }

    if (!nativeAd.advertiser.isNullOrBlank()) {
        advertiserView.visibility = View.VISIBLE
        advertiserView.text = nativeAd.advertiser
        advertiserView.setTextColor(secondaryColor)
    } else {
        advertiserView.visibility = View.INVISIBLE
    }

    val icon = nativeAd.icon
    if (icon != null && icon.drawable != null) {
        iconView.visibility = View.VISIBLE
        iconView.setImageDrawable(icon.drawable)
    } else {
        iconView.visibility = View.GONE
    }

    if (showMedia && nativeAd.mediaContent != null) {
        mediaView.visibility = View.VISIBLE
        mediaView.mediaContent = nativeAd.mediaContent
    } else {
        mediaView.visibility = View.GONE
    }

    val rating = nativeAd.starRating
    if (rating != null && rating > 0.0) {
        starsView.visibility = View.VISIBLE
        starsView.rating = rating.toFloat()
    } else {
        starsView.visibility = View.GONE
    }

    if (!nativeAd.callToAction.isNullOrBlank()) {
        ctaView.visibility = View.VISIBLE
        ctaView.text = nativeAd.callToAction
    } else {
        ctaView.visibility = View.GONE
    }

    adView.setNativeAd(nativeAd)
}
