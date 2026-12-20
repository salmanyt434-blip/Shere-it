package com.example.transfer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

object PermissionHelper {
    fun requiredNearbyPermissions(): List<String> {
        val list = mutableListOf<String>()
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                list += Manifest.permission.BLUETOOTH_SCAN
                list += Manifest.permission.BLUETOOTH_ADVERTISE
                list += Manifest.permission.BLUETOOTH_CONNECT
                list += Manifest.permission.NEARBY_WIFI_DEVICES
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                list += Manifest.permission.BLUETOOTH_SCAN
                list += Manifest.permission.BLUETOOTH_ADVERTISE
                list += Manifest.permission.BLUETOOTH_CONNECT
                list += Manifest.permission.ACCESS_FINE_LOCATION
            }
            else -> {
                list += Manifest.permission.ACCESS_FINE_LOCATION
            }
        }
        return list
    }

    fun optionalNotificationPermission(): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.POST_NOTIFICATIONS
        } else null

    fun hasNearbyPermissions(context: Context): Boolean {
        return requiredNearbyPermissions().all { perm ->
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasCameraPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }
}
