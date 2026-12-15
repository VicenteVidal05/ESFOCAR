package com.example.esfocar.data.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.esfocar.data.RubricaRepository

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
            val repository = RubricaRepository(applicationContext)
            val success = repository.sincronizarConServidor(correo)
            if (success) {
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
