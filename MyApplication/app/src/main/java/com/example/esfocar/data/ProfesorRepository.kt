package com.example.esfocar.data

import android.content.Context
import com.example.esfocar.data.local.AppDatabase
import com.example.esfocar.data.local.entity.ProfesorEntity
import com.example.esfocar.data.remote.RetrofitClient
import com.example.esfocar.data.remote.UsuariosApiService
import com.example.esfocar.data.remote.dto.LoginRequestDto
import com.example.esfocar.data.session.SessionManager
import com.example.esfocar.data.sync.SyncScheduler
import com.example.esfocar.model.Profesor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ProfesorRepository(
    context: Context,
    private val api: UsuariosApiService = RetrofitClient.usuariosApi
) {

    private val profesorDao = AppDatabase.obtenerInstancia(context).profesorDao()
    private val sessionManager = SessionManager(context)

    private val syncScheduler = SyncScheduler(context)

    fun haySesionActiva(): Boolean = sessionManager.haySesionActiva()

    fun obtenerCorreoActivo(): String = sessionManager.obtenerCorreoActivo() ?: ""

    fun obtenerNombreActivo(): String = sessionManager.obtenerNombreActivo() ?: ""

    fun cerrarSesion() {
        sessionManager.cerrarSesion()
    }

    suspend fun iniciarSesion(correo: String, contrasena: String): Profesor? = withContext(Dispatchers.IO) {
        // 1. Intenta validar contra el microservicio remoto
        val profesorRemoto = runCatching {
            val response = api.login(LoginRequestDto(correo = correo, password = contrasena))
            if (response.isSuccessful) response.body() else null
        }.getOrNull()

        if (profesorRemoto != null) {
            // Guarda/actualiza copia local en Room
            profesorDao.insertar(
                ProfesorEntity(
                    correo = profesorRemoto.correo,
                    password = profesorRemoto.password,
                    nombre = profesorRemoto.nombre,
                    apellidos = profesorRemoto.apellidos
                )
            )
            sessionManager.guardarSesion(
                correo = profesorRemoto.correo,
                nombre = "${profesorRemoto.nombre} ${profesorRemoto.apellidos}"
            )
            return@withContext profesorRemoto
        }

        // 2. Respaldo offline: busca en Room local
        val local = profesorDao.buscarPorCorreo(correo)
        if (local != null && local.password == contrasena) {
            val profesorLocal = Profesor(
                correo = local.correo,
                password = local.password,
                nombre = local.nombre,
                apellidos = local.apellidos
            )
            // Intenta sincronizar usuario local hacia el backend si no existía allá
            runCatching { api.registrar(profesorLocal) }

            sessionManager.guardarSesion(
                correo = profesorLocal.correo,
                nombre = "${profesorLocal.nombre} ${profesorLocal.apellidos}"
            )
            profesorLocal
        } else {
            null
        }
    }

    suspend fun registrar(profesor: Profesor): Boolean = withContext(Dispatchers.IO) {
        if (profesorDao.existeCorreo(profesor.correo)) {
            return@withContext false
        }

        val resultadoRemoto = runCatching { api.registrar(profesor) }.getOrNull()
        if (resultadoRemoto != null && resultadoRemoto.code() == 409) {
            return@withContext false // Ya existe en servidor
        }

        val entity = ProfesorEntity(
            correo = profesor.correo,
            password = profesor.password,
            nombre = profesor.nombre,
            apellidos = profesor.apellidos
        )
        val insertado = profesorDao.insertar(entity) != -1L
        if (insertado) {
            sessionManager.guardarSesion(
                correo = profesor.correo,
                nombre = "${profesor.nombre} ${profesor.apellidos}"
            )
            // Si resultadoRemoto es null o no fue 2xx, quedó pendiente de subir
            if (resultadoRemoto == null || !resultadoRemoto.isSuccessful) {
                syncScheduler.programarSincronizacion(profesor.correo)
            }
        }
        insertado
    }

    suspend fun sincronizarProfesorConServidor(correo: String): Boolean = withContext(Dispatchers.IO) {
        val local = profesorDao.buscarPorCorreo(correo) ?: return@withContext true
        val profesor = Profesor(
            correo = local.correo,
            password = local.password,
            nombre = local.nombre,
            apellidos = local.apellidos
        )
        val response = runCatching { api.registrar(profesor) }.getOrNull() ?: return@withContext false
        // Es exitoso si se creó ahora (200/201) o si ya existía en Render (409)
        response.isSuccessful || response.code() == 409
    }
}