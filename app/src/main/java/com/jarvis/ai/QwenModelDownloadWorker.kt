package com.jarvis.ai

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.StatFs
import android.util.AtomicFile
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.Properties
import java.util.concurrent.TimeUnit

internal object QwenModelSpec {
    const val FILE_NAME = "Qwen3-8B-Q4_K_M.gguf"
    const val DOWNLOAD_URL = "https://huggingface.co/Qwen/Qwen3-8B-GGUF/resolve/7c41481f57cb95916b40956ab2f0b139b296d974/Qwen3-8B-Q4_K_M.gguf"
    const val EXPECTED_BYTES = 5_027_783_488L
    const val SHA256 = "d98cdcbd03e17ce47681435b5150e34c1417f50b5c0019dd560e4882c5745785"
    const val WORK_NAME = "jarvis-qwen3-8b-q4-k-m"
    const val ACTION_FINISHED = "com.jarvis.ai.QWEN_MODEL_DOWNLOAD_FINISHED"
    const val EXTRA_SUCCESS = "success"
    const val EXTRA_MESSAGE = "message"
}

internal class QwenModelDownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val store = LocalModelFileStore(applicationContext)
        val part = store.downloadPartFile()
        try {
            store.cleanupInterruptedImport()
            if (runCatching { store.existing() }.getOrNull() != null) return@withContext Result.success()

            setForeground(foregroundInfo(0))
            val metadataFile = store.downloadMetadataFile()
            if (part.length() > QwenModelSpec.EXPECTED_BYTES) {
                part.delete()
                metadataFile.delete()
            }
            val resumeMetadata = readMetadata(metadataFile)
            val durableOffset = resumeMetadata.getProperty("durable_bytes")?.toLongOrNull()
            val safeOffset = ModelDownloadProtocol.safeResumeOffset(part.length(), durableOffset) ?: 0L
            val remaining = (QwenModelSpec.EXPECTED_BYTES - safeOffset).coerceAtLeast(0L)
            val required = if (remaining == 0L) 0L else remaining + STORAGE_HEADROOM
            val free = StatFs(part.parentFile!!.absolutePath).availableBytes
            if (free < required) {
                val message = "Для Qwen3 нужно ещё не менее " + ((required - free) / (1024 * 1024)) + " МБ свободного места."
                notifyFinished(false, message)
                return@withContext Result.failure(workDataOf("error" to message))
            }

            downloadResumable(part, store.downloadMetadataFile())
            currentCoroutineContext().ensureActive()
            val installed = store.installDownloadedFile(part, QwenModelSpec.EXPECTED_BYTES, QwenModelSpec.SHA256)
            val completionMessage = if (installed.sha256 == QwenModelSpec.SHA256) {
                "Qwen3 загружена и проверена: " + installed.bytes + " байт, SHA-256 совпадает."
            } else {
                "Во время загрузки была установлена другая локальная модель. Она сохранена; фоновая загрузка не стала её перезаписывать."
            }
            notifyFinished(true, completionMessage)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (integrity: ModelIntegrityException) {
            part.delete()
            store.downloadMetadataFile().delete()
            val message = integrity.message ?: "Проверка модели не пройдена."
            notifyFinished(false, message)
            Result.failure(workDataOf("error" to message))
        } catch (io: IOException) {
            if (runAttemptCount < MAX_RETRIES) {
                Result.retry()
            } else {
                val message = "Загрузка приостановлена после повторных сетевых ошибок. Уже полученные данные сохранены; откройте Джарвис при наличии Wi-Fi для продолжения."
                notifyFinished(false, message)
                Result.failure(workDataOf("error" to message))
            }
        } catch (error: Exception) {
            val message = error.message ?: error.javaClass.simpleName
            notifyFinished(false, message)
            Result.failure(workDataOf("error" to message))
        }
    }

    private suspend fun downloadResumable(part: File, metadataFile: File) {
        var offset = part.length()
        val metadata = readMetadata(metadataFile)
        val durableOffset = metadata.getProperty("durable_bytes")?.toLongOrNull()
        val safeOffset = ModelDownloadProtocol.safeResumeOffset(offset, durableOffset)
        if (safeOffset == null) {
            // Never resume an uncheckpointed fragment.
            part.delete()
            metadataFile.delete()
            offset = 0L
        } else if (offset != safeOffset) {
            // A process/device crash may leave an unsynced tail. Resume only from fsynced bytes.
            offset = safeOffset
            RandomAccessFile(part, "rw").use { it.setLength(offset); it.fd.sync() }
        }
        val savedEtag = metadata.getProperty("etag").orEmpty()
        val savedModified = metadata.getProperty("last_modified").orEmpty()
        val connection = (URL(QwenModelSpec.DOWNLOAD_URL).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 30_000
            readTimeout = 90_000
            requestMethod = "GET"
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("User-Agent", "Jarvis-Android/2.0")
            if (offset > 0L) {
                setRequestProperty("Range", "bytes=$offset-")
                when {
                    savedEtag.isNotBlank() && !savedEtag.startsWith("W/") -> setRequestProperty("If-Range", savedEtag)
                    savedModified.isNotBlank() -> setRequestProperty("If-Range", savedModified)
                }
            }
        }

        try {
            val code = connection.responseCode
            if (code == 416) {
                if (part.length() == QwenModelSpec.EXPECTED_BYTES) return
                part.delete()
                metadataFile.delete()
                throw IOException("Сервер отклонил диапазон продолжения; частичный файл сброшен, повторите загрузку.")
            }
            if (code == 429 || code in 500..599 || code == 408) throw IOException("Временная ошибка сервера модели: HTTP $code")
            if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                throw ModelIntegrityException("Сервер модели вернул HTTP $code.")
            }

            val responseEtag = connection.getHeaderField("ETag").orEmpty()
            val responseModified = connection.getHeaderField("Last-Modified").orEmpty()
            if (offset > 0L && code == HttpURLConnection.HTTP_PARTIAL) {
                val range = ModelDownloadProtocol.parseContentRange(connection.getHeaderField("Content-Range").orEmpty())
                    ?: throw ModelIntegrityException("Сервер вернул некорректный Content-Range.")
                if (range.start != offset || range.total != QwenModelSpec.EXPECTED_BYTES) {
                    throw ModelIntegrityException("Сервер продолжил загрузку с неверного смещения или размера.")
                }
                if (savedEtag.isNotBlank() && responseEtag.isNotBlank() && savedEtag != responseEtag) {
                    part.delete()
                    metadataFile.delete()
                    throw IOException("Версия файла на сервере изменилась; загрузка будет начата заново.")
                }
            } else if (offset > 0L && code == HttpURLConnection.HTTP_OK) {
                part.delete()
                offset = 0L
            } else if (code == HttpURLConnection.HTTP_PARTIAL) {
                if (!ModelDownloadProtocol.matchesRequestedRange(
                        connection.getHeaderField("Content-Range").orEmpty(), 0L, QwenModelSpec.EXPECTED_BYTES
                    )) {
                    throw ModelIntegrityException("Неверный диапазон первой части модели.")
                }
            }

            val responseLength = connection.getHeaderFieldLong("Content-Length", -1L)
            if (responseLength > 0L && responseLength != QwenModelSpec.EXPECTED_BYTES - offset) {
                throw ModelIntegrityException("Размер HTTP-ответа не совпадает с ожидаемым размером модели.")
            }
            val next = Properties().apply {
                if (responseEtag.isNotBlank()) setProperty("etag", responseEtag)
                if (responseModified.isNotBlank()) setProperty("last_modified", responseModified)
                setProperty("durable_bytes", offset.toString())
            }
            writeMetadata(metadataFile, next)

            var lastPercent = -1
            var bytesSinceSync = 0L
            connection.inputStream.use { input ->
                FileOutputStream(part, offset > 0L).use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        val newSize = part.length() + count
                        if (newSize > QwenModelSpec.EXPECTED_BYTES) {
                            throw ModelIntegrityException("Сервер передал больше данных, чем содержит эталонная модель.")
                        }
                        output.write(buffer, 0, count)
                        bytesSinceSync += count
                        if (bytesSinceSync >= SYNC_INTERVAL_BYTES) {
                            output.flush()
                            output.fd.sync()
                            val checkpoint = readMetadata(metadataFile)
                            checkpoint.setProperty("durable_bytes", part.length().toString())
                            writeMetadata(metadataFile, checkpoint)
                            bytesSinceSync = 0L
                        }
                        val percent = ((newSize * 100L) / QwenModelSpec.EXPECTED_BYTES).toInt()
                        if (percent != lastPercent) {
                            lastPercent = percent
                            setProgress(workDataOf("downloaded" to newSize, "total" to QwenModelSpec.EXPECTED_BYTES, "percent" to percent))
                            setForeground(foregroundInfo(percent))
                        }
                    }
                    output.flush()
                    output.fd.sync()
                    val checkpoint = readMetadata(metadataFile)
                    checkpoint.setProperty("durable_bytes", part.length().toString())
                    writeMetadata(metadataFile, checkpoint)
                }
            }
            if (part.length() != QwenModelSpec.EXPECTED_BYTES) {
                throw EOFException("Соединение оборвалось: " + part.length() + " из " + QwenModelSpec.EXPECTED_BYTES + " байт сохранено. Продолжение будет автоматически.")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun readMetadata(file: File): Properties {
        if (!file.isFile) return Properties()
        return runCatching { Properties().apply { AtomicFile(file).openRead().use { load(it) } } }
            .getOrElse { file.delete(); Properties() }
    }

    private fun writeMetadata(file: File, properties: Properties) {
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            properties.store(output, "Qwen3 model download resume metadata")
            atomic.finishWrite(output)
        } catch (error: Exception) {
            atomic.failWrite(output)
            throw error
        }
    }

    private fun foregroundInfo(percent: Int): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Загрузка модели Джарвиса", NotificationManager.IMPORTANCE_LOW))
        }
        val text = if (percent <= 0) "Подключение к серверу Qwen · Wi-Fi" else "Загружено $percent%"
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Джарвис: установка локальной модели")
            .setContentText(text)
            .setProgress(100, percent.coerceIn(0, 100), percent <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Отменить",
                WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
            )
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    private fun notifyFinished(success: Boolean, message: String) {
        applicationContext.sendBroadcast(
            Intent(QwenModelSpec.ACTION_FINISHED)
                .setPackage(applicationContext.packageName)
                .putExtra(QwenModelSpec.EXTRA_SUCCESS, success)
                .putExtra(QwenModelSpec.EXTRA_MESSAGE, message)
        )
    }

    companion object {
        private const val CHANNEL_ID = "jarvis_model_download"
        private const val NOTIFICATION_ID = 2308
        private const val MAX_RETRIES = 100
        private const val STORAGE_HEADROOM = 512L * 1024 * 1024
        private const val SYNC_INTERVAL_BYTES = 8L * 1024 * 1024

        fun enqueue(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresStorageNotLow(true)
                .build()
            val request = OneTimeWorkRequestBuilder<QwenModelDownloadWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(QwenModelSpec.WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }
    }
}
