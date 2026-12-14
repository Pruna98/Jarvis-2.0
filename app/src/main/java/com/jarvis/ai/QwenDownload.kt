package com.jarvis.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.util.AtomicFile
import androidx.work.*
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** The default model is separate from all manually imported models. */
internal object QwenDefault {
    const val JOB = "verified-qwen3-8b-v1"
    const val BYTES = 5027783488L
    const val SHA = "d98cdcbd03e17ce47681435b5150e34c1417f50b5c0019dd560e4882c5745785"
    const val URL = "https://huggingface.co/Qwen/Qwen3-8B-GGUF/resolve/6a569868d07d3bd59e8b97fb001bf8c0b254bb20/Qwen3-8B-Q4_K_M.gguf"
    fun file(c: Context) = File(c.filesDir, "models/default-qwen3-8b-${SHA.take(12)}.gguf")
    fun enqueue(c: Context) {
        val request = OneTimeWorkRequestBuilder<QwenDownload>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
        WorkManager.getInstance(c).enqueueUniqueWork(JOB, ExistingWorkPolicy.KEEP, request)
    }
}

class QwenDownload(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        return try {
            setForegroundAsync(foreground()).get()
            val target = QwenDefault.file(applicationContext)
            if (target.isFile && VerifiedGguf.verify(target, QwenDefault.BYTES, QwenDefault.SHA) { isStopped } != null) return Result.success()
            val dir = checkNotNull(target.parentFile)
            check(dir.isDirectory || dir.mkdirs()) { "Нет каталога для модели." }
            val partial = File(dir, target.name + ".part")
            val marker = AtomicFile(File(dir, target.name + ".validator"))
            if (partial.length() > QwenDefault.BYTES) partial.delete()
            if (dir.usableSpace < QwenDefault.BYTES - partial.length() + 256L * 1024 * 1024)
                return Result.failure(workDataOf("error" to "Нужно освободить место для модели (около 5 ГБ)."))
            if (partial.length() != QwenDefault.BYTES) transfer(partial, marker)
            val version = VerifiedGguf.verify(partial, QwenDefault.BYTES, QwenDefault.SHA) { isStopped }
            if (version == null) {
                partial.delete(); marker.delete()
                return Result.failure(workDataOf("error" to "Модель не прошла проверку GGUF и SHA-256."))
            }
            Files.move(partial.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            marker.delete()
            Result.success()
        } catch (_: Exception) {
            if (runAttemptCount < 8) Result.retry()
            else Result.failure(workDataOf("error" to "Загрузка прервалась. /download возобновит её."))
        }
    }

    private fun transfer(partial: File, marker: AtomicFile) {
        var offset = partial.length()
        val validator = runCatching { marker.readFully().toString(Charsets.UTF_8) }.getOrNull()
        if (offset > 0 && validator.isNullOrBlank()) {
            check(partial.delete())
            offset = 0
        }
        val link = URL(QwenDefault.URL).openConnection() as HttpURLConnection
        link.connectTimeout = 20_000
        link.readTimeout = 30_000
        link.setRequestProperty("Accept-Encoding", "identity")
        if (offset > 0) {
            link.setRequestProperty("Range", "bytes=$offset-")
            link.setRequestProperty("If-Range", validator)
        }
        try {
            val status = link.responseCode
            check(link.url.protocol == "https")
            val nextValidator = link.getHeaderField("ETag")?.takeUnless { it.startsWith("W/") }
                ?: link.getHeaderField("Last-Modified")
            if (status == 206 && offset > 0) {
                if (nextValidator != validator || !VerifiedGguf.validRange(link.getHeaderField("Content-Range"), offset, QwenDefault.BYTES)) {
                    check(partial.delete())
                    marker.delete()
                    throw IOException("Получен другой или неверный диапазон")
                }
            } else if (status == 200) {
                if (partial.exists()) check(partial.delete())
                offset = 0
            } else if (status == 416 && offset > 0) {
                check(partial.delete()); marker.delete(); throw IOException("Диапазон больше недоступен")
            } else throw IOException("HTTP $status")
            if (nextValidator != null) {
                val out = marker.startWrite()
                try { out.write(nextValidator.toByteArray()); marker.finishWrite(out) }
                catch (e: Exception) { marker.failWrite(out); throw e }
            } else marker.delete()
            link.inputStream.use { input ->
                FileOutputStream(partial, offset > 0).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    var update = offset
                    while (true) {
                        if (isStopped) throw InterruptedIOException()
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (offset + n > QwenDefault.BYTES) throw IOException("Превышен размер модели")
                        output.write(buffer, 0, n)
                        offset += n
                        if (offset - update >= 32L * 1024 * 1024) {
                            update = offset
                            setProgressAsync(workDataOf("percent" to (100 * offset / QwenDefault.BYTES).toInt()))
                        }
                    }
                    output.fd.sync()
                }
            }
            if (offset != QwenDefault.BYTES) throw EOFException()
        } finally { link.disconnect() }
    }

    private fun foreground(): ForegroundInfo {
        val channel = "jarvis-model-download"
        applicationContext.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "Загрузка локальной модели", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(applicationContext, channel)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Джарвис загружает Qwen3")
            .setContentText("Около 5 ГБ. После загрузки файл будет проверен.")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Остановить",
                WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)).build()).build()
        return ForegroundInfo(4103, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
}

internal object VerifiedGguf {
    fun validRange(raw: String?, offset: Long, total: Long): Boolean =
        offset in 1 until total && raw == "bytes $offset-${total - 1}/$total"

    fun header(file: File): Int? {
        if (!file.isFile || file.length() < 24) return null
        return DataInputStream(file.inputStream()).use {
            if (it.readInt() != 0x47475546) null
            else Integer.reverseBytes(it.readInt()).takeIf { version -> version in 2..3 }
        }
    }

    fun verify(file: File, expectedSize: Long, expectedSha: String, stopped: () -> Boolean): Int? {
        if (file.length() != expectedSize) return null
        val version = header(file) ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val bytes = ByteArray(1024 * 1024)
            while (true) {
                if (stopped()) throw InterruptedIOException()
                val count = input.read(bytes)
                if (count < 0) break
                digest.update(bytes, 0, count)
            }
        }
        return version.takeIf { digest.digest().joinToString("") { "%02x".format(it) } == expectedSha }
    }
}
