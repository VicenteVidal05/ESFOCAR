package com.example.esfocar.data

import android.content.Context
import com.example.esfocar.data.local.AppDatabase
import com.example.esfocar.data.local.entity.EvaluacionRubricaEntity
import com.example.esfocar.data.local.entity.PlantillaRubricaEntity
import com.example.esfocar.data.remote.RetrofitClient
import com.example.esfocar.data.remote.RubricasApiService
import com.example.esfocar.data.sync.SyncScheduler
import com.example.esfocar.model.EvaluacionRubrica
import com.example.esfocar.model.PlantillaRubrica
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class RubricaRepository(
    private val context: Context,
    private val api: RubricasApiService = RetrofitClient.rubricasApi,
    private val syncScheduler: SyncScheduler = SyncScheduler(context)
) {

    private val rubricaDao = AppDatabase.obtenerInstancia(context).rubricaDao()

    companion object {
        /**
         * Mutex global: protege la sincronización aunque se dispare simultáneamente
         * desde el botón manual y desde SyncWorker (instancias distintas).
         */
        private val mutex = Mutex()
    }

    fun observarPlantillas(correo: String): Flow<List<PlantillaRubrica>> {
        return rubricaDao.obtenerPlantillas(correo).map { lista ->
            lista.map { it.toModel() }
        }
    }

    fun observarEvaluaciones(correo: String): Flow<List<EvaluacionRubrica>> {
        return rubricaDao.obtenerEvaluaciones(correo).map { lista ->
            lista.map { it.toModel() }
        }
    }

    suspend fun guardarPlantilla(plantilla: PlantillaRubrica, esEdicion: Boolean): Boolean = withContext(Dispatchers.IO) {
        // 1. Guarda primero en Room local como pendiente
        val idLocal = if (esEdicion) {
            rubricaDao.actualizarPlantilla(PlantillaRubricaEntity.fromModel(plantilla, sincronizado = false))
            plantilla.id
        } else {
            rubricaDao.insertarPlantilla(PlantillaRubricaEntity.fromModel(plantilla, sincronizado = false)).toInt()
        }

        // 2. Intenta sincronizar dentro del mutex para evitar duplicados con SyncWorker
        val sincronizado = mutex.withLock {
            runCatching {
                val response = if (esEdicion) {
                    api.actualizarPlantilla(idLocal, plantilla.copy(id = idLocal))
                } else {
                    api.crearPlantilla(plantilla.copy(id = 0))
                }
                if (response.isSuccessful && response.body() != null) {
                    val remota = response.body()!!
                    if (!esEdicion && remota.id != idLocal) {
                        rubricaDao.eliminarPlantillaPorId(idLocal)
                    }
                    rubricaDao.insertarPlantilla(PlantillaRubricaEntity.fromModel(remota, sincronizado = true))
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
        }

        // 3. Programa sincronización en segundo plano SOLO si quedó pendiente
        if (!sincronizado) {
            syncScheduler.programarSincronizacion(plantilla.profesorCorreo)
        }

        sincronizado
    }

    suspend fun eliminarPlantilla(plantilla: PlantillaRubrica) = withContext(Dispatchers.IO) {
        rubricaDao.marcarPlantillaEliminada(plantilla.id)
        val borradoRemoto = mutex.withLock {
            runCatching {
                val resp = api.eliminarPlantilla(plantilla.id)
                resp.isSuccessful || resp.code() == 404
            }.getOrDefault(false)
        }
        if (borradoRemoto) {
            rubricaDao.eliminarPlantillaPorId(plantilla.id)
        } else {
            syncScheduler.programarSincronizacion(plantilla.profesorCorreo)
        }
    }

    suspend fun guardarEvaluacion(evaluacion: EvaluacionRubrica, esEdicion: Boolean): Boolean = withContext(Dispatchers.IO) {
        // 1. Guarda primero en Room local
        val idLocal = if (esEdicion) {
            rubricaDao.actualizarEvaluacion(EvaluacionRubricaEntity.fromModel(evaluacion, sincronizado = false))
            evaluacion.id
        } else {
            rubricaDao.insertarEvaluacion(EvaluacionRubricaEntity.fromModel(evaluacion, sincronizado = false)).toInt()
        }

        // 2. Intenta enviar al microservicio Spring Boot
        val sincronizado = runCatching {
            val response = if (esEdicion) {
                api.actualizarEvaluacion(idLocal, evaluacion.copy(id = idLocal))
            } else {
                api.crearEvaluacion(evaluacion.copy(id = 0))
            }
            if (response.isSuccessful && response.body() != null) {
                val remota = response.body()!!.copy(rutaPdf = evaluacion.rutaPdf)
                if (!esEdicion && remota.id != idLocal) {
                    rubricaDao.eliminarEvaluacionPorId(idLocal)
                }
                rubricaDao.insertarEvaluacion(EvaluacionRubricaEntity.fromModel(remota, sincronizado = true))
                true
            } else {
                false
            }
        }.getOrDefault(false)

        // 3. Programa sincronización en segundo plano
        syncScheduler.programarSincronizacion(evaluacion.profesorCorreo)

        sincronizado
    }

    suspend fun eliminarEvaluacion(evaluacion: EvaluacionRubrica) = withContext(Dispatchers.IO) {
        rubricaDao.marcarEvaluacionEliminada(evaluacion.id)
        val borradoRemoto = mutex.withLock {
            runCatching {
                val resp = api.eliminarEvaluacion(evaluacion.id)
                resp.isSuccessful || resp.code() == 404
            }.getOrDefault(false)
        }
        if (borradoRemoto) {
            rubricaDao.eliminarEvaluacionPorId(evaluacion.id)
        } else {
            syncScheduler.programarSincronizacion(evaluacion.profesorCorreo)
        }
    }

    suspend fun sincronizarConServidor(correo: String): Boolean = mutex.withLock {
        try {
            // 1. Obtener estado actual de Neon para distinguir creaciones vs ediciones offline
            val remotasPlantillasIniciales = api.obtenerPlantillas(correo)
            val idsRemotosPlantillas = remotasPlantillasIniciales.map { it.id }.toSet()

            // 2. Subir plantillas pendientes (DELETE, PUT si ya existía en Neon, POST si es nueva local)
            val plantillasPendientes = rubricaDao.obtenerPlantillasPendientes(correo)
            for (pendiente in plantillasPendientes) {
                if (pendiente.eliminado) {
                    val respDel = api.eliminarPlantilla(pendiente.id)
                    if (respDel.isSuccessful || respDel.code() == 404) {
                        rubricaDao.eliminarPlantillaPorId(pendiente.id)
                    }
                    continue
                }

                val esEdicionRemota = pendiente.id in idsRemotosPlantillas
                val resp = if (esEdicionRemota) {
                    api.actualizarPlantilla(pendiente.id, pendiente.toModel())
                } else {
                    api.crearPlantilla(pendiente.toModel().copy(id = 0))
                }
                if (resp.isSuccessful && resp.body() != null) {
                    val remota = resp.body()!!
                    if (!esEdicionRemota && remota.id != pendiente.id) {
                        rubricaDao.actualizarPlantillaIdEnEvaluaciones(pendiente.id, remota.id)
                        rubricaDao.eliminarPlantillaPorId(pendiente.id)
                    }
                    rubricaDao.insertarPlantilla(PlantillaRubricaEntity.fromModel(remota, sincronizado = true))
                }
            }

            // 3. Obtener evaluaciones en Neon y subir pendientes (DELETE, PUT o POST)
            val remotasEvaluacionesIniciales = api.obtenerEvaluaciones(correo)
            val idsRemotosEvaluaciones = remotasEvaluacionesIniciales.map { it.id }.toSet()

            val evaluacionesPendientes = rubricaDao.obtenerEvaluacionesPendientes(correo)
            for (pendiente in evaluacionesPendientes) {
                if (pendiente.eliminado) {
                    val respDel = api.eliminarEvaluacion(pendiente.id)
                    if (respDel.isSuccessful || respDel.code() == 404) {
                        rubricaDao.eliminarEvaluacionPorId(pendiente.id)
                    }
                    continue
                }

                val esEdicionRemota = pendiente.id in idsRemotosEvaluaciones
                val resp = if (esEdicionRemota) {
                    api.actualizarEvaluacion(pendiente.id, pendiente.toModel())
                } else {
                    api.crearEvaluacion(pendiente.toModel().copy(id = 0))
                }
                if (resp.isSuccessful && resp.body() != null) {
                    val remotaConRuta = resp.body()!!.copy(rutaPdf = pendiente.rutaPdf)
                    if (!esEdicionRemota && remotaConRuta.id != pendiente.id) {
                        rubricaDao.eliminarEvaluacionPorId(pendiente.id)
                    }
                    rubricaDao.insertarEvaluacion(EvaluacionRubricaEntity.fromModel(remotaConRuta, sincronizado = true))
                }
            }

            // 4. Descargar snapshot final desde Neon respetando pendientes locales no subidos
            val pendientesRestantesPlantillas = rubricaDao.obtenerPlantillasPendientes(correo).map { it.id }.toSet()
            api.obtenerPlantillas(correo).forEach { remota ->
                if (remota.id !in pendientesRestantesPlantillas) {
                    rubricaDao.insertarPlantilla(PlantillaRubricaEntity.fromModel(remota, sincronizado = true))
                }
            }

            val pendientesRestantesEvaluaciones = rubricaDao.obtenerEvaluacionesPendientes(correo).map { it.id }.toSet()
            api.obtenerEvaluaciones(correo).forEach { remota ->
                if (remota.id !in pendientesRestantesEvaluaciones) {
                    rubricaDao.insertarEvaluacion(EvaluacionRubricaEntity.fromModel(remota, sincronizado = true))
                }
            }

            true
        } catch (e: Exception) {
            false
        }
    }
}