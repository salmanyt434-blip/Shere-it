package com.example

import android.app.Application
import com.example.billing.BillingManager
import com.example.data.db.AppDatabase
import com.example.data.db.TransferRepository
import com.example.data.preferences.PreferencesRepository
import com.example.service.TransferNotificationHelper
import com.example.transfer.TransferManager
import com.example.transfer.storage.StorageManager
import com.google.android.gms.ads.MobileAds

class BeamDropApplication : Application() {
    lateinit var preferencesRepository: PreferencesRepository
        private set
    lateinit var transferRepository: TransferRepository
        private set
    lateinit var storageManager: StorageManager
        private set
    lateinit var transferManager: TransferManager
        private set
    lateinit var billingManager: BillingManager
        private set

    override fun onCreate() {
        super.onCreate()
        preferencesRepository = PreferencesRepository(this)
        transferRepository = TransferRepository(AppDatabase.getInstance(this).transferDao())
        storageManager = StorageManager(this)
        transferManager = TransferManager(this, preferencesRepository, transferRepository)
        billingManager = BillingManager(this, preferencesRepository)

        TransferNotificationHelper.ensureChannel(this)

        // Initialize Google Mobile Ads SDK off critical path safely
        runCatching {
            MobileAds.initialize(this) {}
        }

        // Start Google Play Billing connection to verify Remove Ads entitlement
        runCatching {
            billingManager.startConnection()
        }
    }
}
