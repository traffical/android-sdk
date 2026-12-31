package io.traffical.android.internal.platform

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build

/** Tells when the device gets a network. */
internal interface NetworkMonitor {
    /** [onAvailable] can be called on any thread, and also for a network that was there before. */
    fun start(onAvailable: () -> Unit)

    fun stop()
}

internal class AndroidNetworkMonitor(
    context: Context,
) : NetworkMonitor {
    private val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var callback: ConnectivityManager.NetworkCallback? = null

    // The manifest of the SDK declares the permission. An app can remove it again. Then this throws
    // a SecurityException, the caller contains it, and events wait for the timer instead.
    @SuppressLint("MissingPermission")
    override fun start(onAvailable: () -> Unit) {
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = onAvailable()
            }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            manager?.registerDefaultNetworkCallback(callback)
        } else {
            val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
            manager?.registerNetworkCallback(request, callback)
        }
        this.callback = callback
    }

    override fun stop() {
        callback?.let { manager?.unregisterNetworkCallback(it) }
        callback = null
    }
}
