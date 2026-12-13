package com.jarvis.ai

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Imports a user-selected GGUF into private app storage.
 * A previous valid model is kept until the new file passes every check.
 */
internal class LocalModelFileStore(context: Context) {
    private val root = File(context.filesDir, "models")
    private val resolver = context.contentResolver

    data class ImportedModel(val file: File, val bytes: Long, val sha256: String, val ggufVersion: Int)

    suspend fun import(uri: Uri): ImportedModel = withContext(Dispatchers.IO) {
        IMPORT_LOCK.withLock {
            check(root.isDirectory || root.mkdirs()) { "Не удалось создать каталог моделей." }
            val temp = File(root, "qwen3-8b-q4_k_m.gguf.importing")
            val target = File(root, "qwen3-8b-q4_k_m.gguf")
            val backup = File(root, "qwen3-8b-q4_k_m.gguf.previous")
            val declaredLength = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
            require(declaredLength <= MAX_MODEL_BYTES) { "Файл модели превышает допустимый размер 12 ГБ." }
            val available = StatFs(root.absolutePath).availableBytes
            require(available >= (if (declaredLength > 0) declaredLength else MIN_FREE_BYTES) + STORAGE_HEADROOM) {
                "Недостаточно свободного места для безопасного импорта модели."
            }

            temp.delete()
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            try {
                val input = requireNotNull(resolver.openInputStream(uri)) { "Не удалось открыть выбранный файл." }
                input.use { source ->
                    FileOutputStream(temp).use { output ->
                        val buffer = ByteArray(1024 * 1024)
                        while (true) {
                            val count = source.read(buffer)
                            if (count < 0) break
                            total += count
                            require(total <= MAX_MODEL_BYTES) { "Файл модели превышает допустимый размер 12 ГБ." }
                            output.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                        }
                        output.fd.sync()
                    }
                }
                require(total >= MIN_GGUF_BYTES) { "Файл слишком мал и не похож на полноценную GGUF-модель." }
                if (declaredLength > 0) require(total == declaredLength) { "Размер импортированного файла не совпадает с исходным." }
                val header = ByteArray(8)
                temp.inputStream().use { input ->
                    require(input.read(header) == header.size) { "Не удалось прочитать заголовок GGUF." }
                }
                require(String(header, 0, 4, Charsets.US_ASCII) == "GGUF") { "Выбранный файл не является GGUF." }
                val version = (header[4].toInt() and 0xff) or
                    ((header[5].toInt() and 0xff) shl 8) or
                    ((header[6].toInt() and 0xff) shl 16) or
                    ((header[7].toInt() and 0xff) shl 24)
                require(version in 2..3) { "Неподдерживаемая версия GGUF: $version." }

                backup.delete()
                if (target.exists()) check(target.renameTo(backup)) { "Не удалось сохранить предыдущую модель." }
                if (!temp.renameTo(target)) {
                    if (backup.exists()) backup.renameTo(target)
                    error("Не удалось атомарно установить новую модель.")
                }
                val sha = digest.digest().joinToString("") { "%02x".format(it) }
                val checksum = AtomicFile(File(root, target.name + ".sha256"))
                val stream = checksum.startWrite()
                try {
                    stream.write(sha.toByteArray(Charsets.US_ASCII))
                    stream.write('\n'.code)
                    checksum.finishWrite(stream)
                } catch (error: Exception) {
                    checksum.failWrite(stream)
                    target.delete()
                    if (backup.exists()) backup.renameTo(target)
                    throw error
                }
                backup.delete()
                ImportedModel(target, total, sha, version)
            } catch (error: Exception) {
                temp.delete()
                throw error
            }
        }
    }

    fun cleanupInterruptedImport() {
        File(root, "qwen3-8b-q4_k_m.gguf.importing").delete()
        val target = File(root, "qwen3-8b-q4_k_m.gguf")
        val backup = File(root, "qwen3-8b-q4_k_m.gguf.previous")
        if (!target.exists() && backup.exists()) backup.renameTo(target) else backup.delete()
    }

    private companion object {
        val IMPORT_LOCK = ReentrantLock()
        const val MAX_MODEL_BYTES = 12L * 1024 * 1024 * 1024
        const val MIN_FREE_BYTES = 512L * 1024 * 1024
        const val STORAGE_HEADROOM = 256L * 1024 * 1024
        const val MIN_GGUF_BYTES = 24L
    }
}
