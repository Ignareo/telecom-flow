package com.keke.telecomflow.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** 闸门输入快照：activeNetwork + NET_CAPABILITY_INTERNET（PLAN §7.4）。 */
class NetworkState(private val context: Context) {

    fun isOnline(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
