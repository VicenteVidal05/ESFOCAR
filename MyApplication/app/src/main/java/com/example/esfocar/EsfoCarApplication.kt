package com.example.esfocar

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.example.esfocar.data.ProfesorRepository
import com.example.esfocar.data.sync.SyncScheduler

class EsfoCarApplication : Application() {

    private val connectivityManager by lazy {
        getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
    }

    private val profesorRepository by lazy {
        ProfesorRepository(this)
    }

    private val syncScheduler by lazy {
        SyncScheduler(this)
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val correo = profesorRepository.obtenerCorreoActivo()
            if (correo.isNotBlank()) {
                syncScheduler.programarSincronizacion(correo)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        registerConnectivityCallback()
    }

    private fun registerConnectivityCallback() {
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        connectivityManager.registerNetworkCallback(request, networkCallback)
    }

    override fun onTerminate() {
        super.onTerminate()
        try {
            connectivityManager.unregisterNetworkCallback(networkCallback)
        } catch (e: Exception) {
            // Ignore
        }
    }
}
