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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BillingUiState(
    val isConnected: Boolean = false,
    val isLoading: Boolean = false,
    val productAvailable: Boolean = false,
    val formattedPrice: String? = null,
    val isAdFree: Boolean = false,
    val statusMessage: String? = null
)

/**
 * Google Play Billing integration for the one-time "Remove Ads" purchase.
 * Never fakes premium entitlement: [PreferencesRepository.setAdFreeVerified] is only updated
 * from real Google Play Billing purchase verification responses.
 */
class BillingManager(
    context: Context,
    private val preferencesRepository: PreferencesRepository
) : PurchasesUpdatedListener {

    companion object {
        const val PRODUCT_ID_REMOVE_ADS = "beamdrop_remove_ads"
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _uiState = MutableStateFlow(BillingUiState())
    val uiState: StateFlow<BillingUiState> = _uiState.asStateFlow()

    private var removeAdsProductDetails: ProductDetails? = null

    private val billingClient: BillingClient = BillingClient.newBuilder(appContext)
        .setListener(this)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder()
                .enableOneTimeProducts()
                .build()
        )
        .build()

    init {
        scope.launch {
            preferencesRepository.preferencesFlow.collect { prefs ->
                _uiState.update { it.copy(isAdFree = prefs.isAdFree) }
            }
        }
    }

    fun startConnection() {
        if (billingClient.isReady) {
            queryProductAndPurchases()
            return
        }
        _uiState.update { it.copy(isLoading = true, statusMessage = null) }
        billingClient.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    _uiState.update { it.copy(isConnected = true, isLoading = false) }
                    queryProductAndPurchases()
                } else {
                    _uiState.update {
                        it.copy(
                            isConnected = false,
                            isLoading = false,
                            productAvailable = false,
                            statusMessage = "Google Play Billing unavailable on this device."
                        )
                    }
                }
            }

            override fun onBillingServiceDisconnected() {
                _uiState.update { it.copy(isConnected = false, isLoading = false) }
            }
        })
    }

    fun queryProductAndPurchases() {
        queryRemoveAdsProduct()
        restorePurchases(silent = true)
    }

    private fun queryRemoveAdsProduct() {
        if (!billingClient.isReady) return
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(PRODUCT_ID_REMOVE_ADS)
                        .setProductType(BillingClient.ProductType.INAPP)
                        .build()
                )
            )
            .build()

        billingClient.queryProductDetailsAsync(params) { result, detailsList ->
            val details = detailsList.firstOrNull { it.productId == PRODUCT_ID_REMOVE_ADS }
            removeAdsProductDetails = details
            val price = details?.oneTimePurchaseOfferDetails?.formattedPrice
            if (result.responseCode == BillingClient.BillingResponseCode.OK && details != null && price != null) {
                _uiState.update {
                    it.copy(
                        productAvailable = true,
                        formattedPrice = price,
                        statusMessage = null
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        productAvailable = false,
                        formattedPrice = null,
                        statusMessage = "Product not configured in Google Play Console yet."
                    )
                }
            }
        }
    }

    fun launchPurchase(activity: Activity) {
        val details = removeAdsProductDetails
        if (!billingClient.isReady || details == null) {
            _uiState.update {
                it.copy(
                    statusMessage = "Purchase unavailable right now. Ensure Google Play is active and try again."
                )
            }
            startConnection()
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

        val result = billingClient.launchBillingFlow(activity, flowParams)
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            _uiState.update {
                it.copy(statusMessage = "Could not start purchase: ${result.debugMessage}")
            }
        }
    }

    fun restorePurchases(silent: Boolean = false) {
        if (!billingClient.isReady) {
            if (!silent) {
                _uiState.update {
                    it.copy(statusMessage = "Google Play Billing is not connected.")
                }
            }
            startConnection()
            return
        }

        if (!silent) {
            _uiState.update { it.copy(isLoading = true, statusMessage = null) }
        }

        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()

        billingClient.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                if (!silent) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            statusMessage = "Could not verify purchases right now."
                        )
                    }
                }
                return@queryPurchasesAsync
            }

            val validPurchase = purchases.firstOrNull { purchase ->
                purchase.products.contains(PRODUCT_ID_REMOVE_ADS) &&
                    purchase.purchaseState == Purchase.PurchaseState.PURCHASED
            }

            if (validPurchase != null) {
                handleVerifiedPurchase(validPurchase, silent)
            } else {
                scope.launch {
                    preferencesRepository.setAdFreeVerified(false)
                }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        statusMessage = if (silent) it.statusMessage else "No previous Remove Ads purchase found."
                    )
                }
            }
        }
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: List<Purchase>?) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                purchases.orEmpty()
                    .filter { it.products.contains(PRODUCT_ID_REMOVE_ADS) }
                    .forEach { purchase ->
                        when (purchase.purchaseState) {
                            Purchase.PurchaseState.PURCHASED -> handleVerifiedPurchase(purchase, silent = false)
                            Purchase.PurchaseState.PENDING -> {
                                _uiState.update {
                                    it.copy(statusMessage = "Purchase is pending confirmation from Google Play.")
                                }
                            }
                            else -> Unit
                        }
                    }
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                _uiState.update { it.copy(statusMessage = "Purchase canceled.") }
            }
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                restorePurchases(silent = false)
            }
            else -> {
                _uiState.update {
                    it.copy(statusMessage = "Purchase could not be completed. Please try again.")
                }
            }
        }
    }

    private fun handleVerifiedPurchase(purchase: Purchase, silent: Boolean) {
        if (purchase.isAcknowledged) {
            scope.launch {
                preferencesRepository.setAdFreeVerified(true)
            }
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isAdFree = true,
                    statusMessage = if (silent) null else "Remove Ads restored. Thank you!"
                )
            }
            return
        }

        val ackParams = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()

        billingClient.acknowledgePurchase(ackParams) { ackResult ->
            if (ackResult.responseCode == BillingClient.BillingResponseCode.OK) {
                scope.launch {
                    preferencesRepository.setAdFreeVerified(true)
                }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isAdFree = true,
                        statusMessage = "Remove Ads activated. Thank you!"
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        statusMessage = "Purchase verification pending. Please tap Restore shortly."
                    )
                }
            }
        }
    }

    fun release() {
        runCatching { billingClient.endConnection() }
    }
}
