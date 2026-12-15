package com.example.esfocar

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import com.example.esfocar.data.DocumentoRepository
import com.example.esfocar.data.ProfesorRepository
import com.example.esfocar.data.RubricaRepository
import com.example.esfocar.ui.MenuScreen
import com.example.esfocar.ui.theme.ESFOCARTheme
import com.example.esfocar.viewmodel.MenuViewModel

class MenuActivity : ComponentActivity() {

    private lateinit var viewModel: MenuViewModel

    private val connectivityManager by lazy {
        getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (::viewModel.isInitialized) {
                viewModel.sincronizarAhora(silencioso = true)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val profesorRepository = ProfesorRepository(this)
        val documentoRepository = DocumentoRepository(this)
        val rubricaRepository = RubricaRepository(this)

        val factory = MenuViewModel.Factory(
            profesorRepository = profesorRepository,
            documentoRepository = documentoRepository,
            rubricaRepository = rubricaRepository
        )
        viewModel = ViewModelProvider(this, factory)[MenuViewModel::class.java]

        setContent {
            ESFOCARTheme(darkTheme = true) {
                MenuScreen(
                    viewModel = viewModel,
                    onLogout = {
                        val intent = Intent(this, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                        }
                        startActivity(intent)
                        finish()
                    }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        runCatching {
            connectivityManager.registerDefaultNetworkCallback(networkCallback)
        }
    }

    override fun onStop() {
        super.onStop()
        runCatching {
            connectivityManager.unregisterNetworkCallback(networkCallback)
        }
    }
}