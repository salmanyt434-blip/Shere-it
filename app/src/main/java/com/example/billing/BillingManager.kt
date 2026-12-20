package com.example.billing

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.example.data.preferences.PreferencesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class BillingUiState(
    val isConnecting: Boolean = false,
    val isStoreReady: Boolean = false,
    val formattedPrice: String? = null,
    val isPurchased: Boolean = false,
    val message: String? = null
)

/**
 * Real Google Play Billing integration for the one-time non-consumable "Remove Ads" purchase.
 * Never fakes premium entitlement. Updates DataStore only upon verified Play Billing confirmation.
 */
class BillingManager(
    context: Context,
    private val preferencesRepository: PreferencesRepository
) : PurchasesUpdatedListener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _uiState = MutableStateFlow(BillingUiState())
    val uiState: StateFlow<BillingUiState> = _uiState.asStateFlow()

    private var productDetails: ProductDetails? = null

    private val billingClient: BillingClient = BillingClient.newBuilder(context.applicationContext)
        .setListener(this)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder().enableOneTimeProducts().build()
        )
        .build()

    fun startConnection() {
        if (billingClient.isReady) {
            queryProductAndPurchases()
            return
        }
        _uiState.value = _uiState.value.copy(isConnecting = true, message = null)
        billingClient.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    _uiState.value = _uiState.value.copy(isConnecting = false, isStoreReady = true)
                    queryProductAndPurchases()
                } else {
                    _uiState.value = _uiState.value.copy(
                        isConnecting = false,
                        isStoreReady = false,
                        message = "Google Play Billing is unavailable on this device."
                    )
                }
            }

            override fun onBillingServiceDisconnected() {
                _uiState.value = _uiState.value.copy(isStoreReady = false)
            }
        })
    }

    private fun queryProductAndPurchases() {
        val productList = listOf(
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(PRODUCT_ID_REMOVE_ADS)
                .setProductType(BillingClient.ProductType.INAPP)
                .build()
        )
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(productList)
            .build()

        billingClient.queryProductDetailsAsync(params) { billingResult, list ->
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK && list.isNotEmpty()) {
                val details = list.first()
                productDetails = details
                val price = details.oneTimePurchaseOfferDetails?.formattedPrice
                _uiState.value = _uiState.value.copy(formattedPrice = price, message = null)
            } else {
                _uiState.value = _uiState.value.copy(
                    formattedPrice = null,
                    message = "In-app product isn't configured in Play Console yet."
                )
            }
        }
        restorePurchases(silent = true)
    }

    fun launchPurchase(activity: Activity) {
        val details = productDetails
        if (details == null) {
            _uiState.value = _uiState.value.copy(
                message = "Purchase unavailable right now. Make sure the app is installed via Google Play."
            )
            return
        }
        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(
                listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(details)
                        .build()
                )
            )
            .build()
        billingClient.launchBillingFlow(activity, flowParams)
    }

    fun restorePurchases(silent: Boolean = false) {
        if (!billingClient.isReady) {
            if (!silent) startConnection()
            return
        }
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        billingClient.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                val match = purchases.firstOrNull {
                    it.products.contains(PRODUCT_ID_REMOVE_ADS) &&
                        it.purchaseState == Purchase.PurchaseState.PURCHASED
                }
                if (match != null) {
                    handleVerifiedPurchase(match)
                    if (!silent) {
                        _uiState.value = _uiState.value.copy(message = "Ad-free purchase restored.")
                    }
                } else {
                    scope.launch { preferencesRepository.setAdFreeVerified(false) }
                    _uiState.value = _uiState.value.copy(
                        isPurchased = false,
                        message = if (silent) _uiState.value.message else "No previous purchase found."
                    )
                }
            } else if (!silent) {
                _uiState.value = _uiState.value.copy(message = "Could not verify purchases right now.")
            }
        }
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                purchases?.forEach { purchase ->
                    if (purchase.products.contains(PRODUCT_ID_REMOVE_ADS) &&
                        purchase.purchaseState == Purchase.PurchaseState.PURCHASED
                    ) {
                        handleVerifiedPurchase(purchase)
                    }
                }
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                _uiState.value = _uiState.value.copy(message = "Purchase cancelled.")
            }
            else -> {
                _uiState.value = _uiState.value.copy(
                    message = result.debugMessage.ifBlank { "Purchase could not be completed." }
                )
            }
        }
    }

    private fun handleVerifiedPurchase(purchase: Purchase) {
        if (!purchase.isAcknowledged) {
            val ackParams = AcknowledgePurchaseParams.newBuilder()
                .setPurchaseToken(purchase.purchaseToken)
                .build()
            billingClient.acknowledgePurchase(ackParams) { ackResult ->
                if (ackResult.responseCode == BillingClient.BillingResponseCode.OK) {
                    scope.launch { preferencesRepository.setAdFreeVerified(true) }
                    _uiState.value = _uiState.value.copy(isPurchased = true, message = "Ads removed. Thank you!")
                }
            }
        } else {
            scope.launch { preferencesRepository.setAdFreeVerified(true) }
            _uiState.value = _uiState.value.copy(isPurchased = true)
        }
    }

    fun release() {
        runCatching { billingClient.endConnection() }
    }

    companion object {
        const val PRODUCT_ID_REMOVE_ADS = "beamdrop_remove_ads"
    }
}
