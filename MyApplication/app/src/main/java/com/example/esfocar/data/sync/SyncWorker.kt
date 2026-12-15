package com.example.esfocar.data.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.esfocar.data.RubricaRepository
import com.example.esfocar.data.ProfesorRepository

class SyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val correo = inputData.getString(KEY_PROFESOR_CORREO)
        if (correo.isNullOrBlank()) {
            return Result.failure()
        }

        return try {
            val profesorRepo = ProfesorRepository(applicationContext)
            val profesorSincronizado = profesorRepo.sincronizarProfesorConServidor(correo)

            val rubricaRepo = RubricaRepository(applicationContext)
            val rubricasSincronizadas = rubricaRepo.sincronizarConServidor(correo)

            if (profesorSincronizado && rubricasSincronizadas) {
                Result.success()
            } else {
                Result.retry()
            }
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val KEY_PROFESOR_CORREO = "profesor_correo"
        const val WORK_NAME = "sync_rubricas_worker"

        fun crearDataInput(correo: String) = workDataOf(KEY_PROFESOR_CORREO to correo)
    }
}
