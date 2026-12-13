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

    data class ImportedModel(val file: File, val bytes: Long, val sha256: String, val ggufVersion: Int, val hadPrevious: Boolean)

    suspend fun import(uri: Uri): ImportedModel = withContext(Dispatchers.IO) {
        IMPORT_LOCK.withLock {
            check(root.isDirectory || root.mkdirs()) { "Не удалось создать каталог моделей." }
            val temp = File(root, "qwen3-8b-q4_k_m.gguf.importing")
            val target = File(root, "qwen3-8b-q4_k_m.gguf")
            val backup = File(root, "qwen3-8b-q4_k_m.gguf.previous")
            val checksumFile = File(root, target.name + ".sha256")
            val checksumBackup = File(root, target.name + ".sha256.previous")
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
                if (version !in 2..3) throw ModelIntegrityException("Неподдерживаемая версия GGUF: $version.")

                backup.delete()
                checksumBackup.delete()
                val hadPrevious = target.exists()
                if (hadPrevious) check(target.renameTo(backup)) { "Не удалось сохранить предыдущую модель." }
                if (checksumFile.exists()) check(checksumFile.renameTo(checksumBackup)) { "Не удалось сохранить контрольную сумму предыдущей модели." }
                if (!temp.renameTo(target)) {
                    if (backup.exists()) backup.renameTo(target)
                    if (checksumBackup.exists()) checksumBackup.renameTo(checksumFile)
                    error("Не удалось атомарно установить новую модель.")
                }
                val sha = digest.digest().joinToString("") { "%02x".format(it) }
                val checksum = AtomicFile(checksumFile)
                val stream = checksum.startWrite()
                try {
                    stream.write(sha.toByteArray(Charsets.US_ASCII))
                    stream.write('\n'.code)
                    checksum.finishWrite(stream)
                } catch (error: Exception) {
                    checksum.failWrite(stream)
                    target.delete()
                    if (backup.exists()) backup.renameTo(target)
                    if (checksumBackup.exists()) checksumBackup.renameTo(checksumFile)
                    throw error
                }
                ImportedModel(target, total, sha, version, hadPrevious)
            } catch (error: Exception) {
                temp.delete()
                if (!target.exists() && backup.exists()) backup.renameTo(target)
                if (!checksumFile.exists() && checksumBackup.exists()) checksumBackup.renameTo(checksumFile)
                throw error
            }
        }
    }


    /** Stable paths for a resumable download. The partial file is never treated as an installed model. */
    fun downloadPartFile(): File {
        check(root.isDirectory || root.mkdirs()) { "Не удалось создать каталог моделей." }
        return File(root, "qwen3-8b-q4_k_m.gguf.download.part")
    }

    fun downloadMetadataFile(): File = File(root, "qwen3-8b-q4_k_m.gguf.download.meta")

    /** Verify the pinned upstream bytes, then atomically promote the partial file to the active model. */
    fun installDownloadedFile(part: File, expectedBytes: Long, expectedSha256: String): ImportedModel =
        IMPORT_LOCK.withLock {
            check(part.canonicalFile == downloadPartFile().canonicalFile) { "Недопустимый путь временной модели." }
            // A user may import another GGUF while this background download is in flight.
            // Never replace a model that became valid after the worker started.
            val alreadyInstalled = runCatching { existingUnlocked() }.getOrNull()
            if (alreadyInstalled != null) {
                part.delete()
                downloadMetadataFile().delete()
                return@withLock alreadyInstalled
            }
            if (!part.isFile || part.length() != expectedBytes) throw ModelIntegrityException("Размер загруженной модели не совпадает с эталонным.")
            val digest = MessageDigest.getInstance("SHA-256")
            part.inputStream().buffered().use { input ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            if (sha != expectedSha256) throw ModelIntegrityException("SHA-256 модели не совпадает с эталоном Qwen. Частичный файл будет удалён.")
            val header = ByteArray(8)
            part.inputStream().use { input ->
                if (input.read(header) != header.size || String(header, 0, 4, Charsets.US_ASCII) != "GGUF") {
                    throw ModelIntegrityException("Загруженный файл не является GGUF-моделью.")
                }
            }
            val version = (header[4].toInt() and 0xff) or
                ((header[5].toInt() and 0xff) shl 8) or
                ((header[6].toInt() and 0xff) shl 16) or
                ((header[7].toInt() and 0xff) shl 24)
            if (version !in 2..3) throw ModelIntegrityException("Неподдерживаемая версия GGUF: $version.")

            val target = File(root, "qwen3-8b-q4_k_m.gguf")
            val backup = File(root, target.name + ".previous")
            val checksumFile = File(root, target.name + ".sha256")
            val checksumBackup = File(root, target.name + ".sha256.previous")
            backup.delete()
            checksumBackup.delete()
            val hadPrevious = target.exists()
            if (hadPrevious) check(target.renameTo(backup)) { "Не удалось сохранить прежнюю локальную модель." }
            if (checksumFile.exists() && !checksumFile.renameTo(checksumBackup)) {
                if (backup.exists()) backup.renameTo(target)
                error("Не удалось сохранить контрольную сумму прежней модели.")
            }
            if (!part.renameTo(target)) {
                if (backup.exists()) backup.renameTo(target)
                if (checksumBackup.exists()) checksumBackup.renameTo(checksumFile)
                error("Не удалось атомарно установить загруженную модель.")
            }
            val atomic = AtomicFile(checksumFile)
            val stream = atomic.startWrite()
            try {
                stream.write(sha.toByteArray(Charsets.US_ASCII))
                stream.write('\n'.code)
                atomic.finishWrite(stream)
            } catch (error: Exception) {
                atomic.failWrite(stream)
                target.delete()
                if (backup.exists()) backup.renameTo(target)
                if (checksumBackup.exists()) checksumBackup.renameTo(checksumFile)
                throw error
            }
            downloadMetadataFile().delete()
            ImportedModel(target, expectedBytes, sha, version, hadPrevious)
        }

    /** Re-open the last installed model after process restart and verify its stored SHA-256. */
    fun existing(): ImportedModel? = IMPORT_LOCK.withLock { existingUnlocked() }

    private fun existingUnlocked(): ImportedModel? {
        val target = File(root, "qwen3-8b-q4_k_m.gguf")
        val checksum = File(root, target.name + ".sha256")
        if (!target.isFile || !checksum.isFile || target.length() < MIN_GGUF_BYTES) return null
        val expected = checksum.readText(Charsets.US_ASCII).trim()
        require(expected.matches(Regex("[0-9a-f]{64}"))) { "Контрольная сумма локальной модели повреждена." }
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        target.inputStream().buffered().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                digest.update(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        require(actual == expected) { "SHA-256 локальной модели не совпадает. Повторно импортируйте GGUF через /model." }
        val header = ByteArray(8)
        target.inputStream().use { input -> require(input.read(header) == header.size && String(header, 0, 4, Charsets.US_ASCII) == "GGUF") { "Файл локальной модели больше не является корректной GGUF-моделью." } }
        val version = (header[4].toInt() and 0xff) or
            ((header[5].toInt() and 0xff) shl 8) or
            ((header[6].toInt() and 0xff) shl 16) or
            ((header[7].toInt() and 0xff) shl 24)
        require(version in 2..3) { "Неподдерживаемая версия GGUF: $version." }
        return ImportedModel(target, total, actual, version, File(root, target.name + ".previous").exists())
    }

    fun confirm(model: ImportedModel) = IMPORT_LOCK.withLock {
        File(root, model.file.name + ".previous").delete()
        File(root, model.file.name + ".sha256.previous").delete()
    }

    fun rollback(model: ImportedModel) = IMPORT_LOCK.withLock {
        val target = model.file
        val backup = File(root, target.name + ".previous")
        val checksum = File(root, target.name + ".sha256")
        val checksumBackup = File(root, target.name + ".sha256.previous")
        target.delete()
        checksum.delete()
        if (model.hadPrevious && backup.exists()) check(backup.renameTo(target)) { "Не удалось восстановить предыдущую модель." }
        if (checksumBackup.exists()) check(checksumBackup.renameTo(checksum)) { "Не удалось восстановить контрольную сумму предыдущей модели." }
    }

    fun cleanupInterruptedImport() = IMPORT_LOCK.withLock {
        File(root, "qwen3-8b-q4_k_m.gguf.importing").delete()
        val target = File(root, "qwen3-8b-q4_k_m.gguf")
        val backup = File(root, target.name + ".previous")
        val checksum = File(root, target.name + ".sha256")
        val checksumBackup = File(root, target.name + ".sha256.previous")
        // A crash between model promotion and checksum commit must restore the previous pair.
        if (backup.exists() && (!target.exists() || !checksum.exists())) {
            target.delete()
            checksum.delete()
            check(backup.renameTo(target)) { "Не удалось восстановить предыдущую модель после прерванной установки." }
            if (checksumBackup.exists()) check(checksumBackup.renameTo(checksum)) {
                "Не удалось восстановить контрольную сумму предыдущей модели."
            }
        } else if (!checksum.exists() && checksumBackup.exists()) {
            check(checksumBackup.renameTo(checksum)) { "Не удалось восстановить контрольную сумму предыдущей модели." }
        }
    }

    private companion object {
        val IMPORT_LOCK = ReentrantLock()
        const val MAX_MODEL_BYTES = 12L * 1024 * 1024 * 1024
        const val MIN_FREE_BYTES = 512L * 1024 * 1024
        const val STORAGE_HEADROOM = 256L * 1024 * 1024
        const val MIN_GGUF_BYTES = 24L
    }
}
