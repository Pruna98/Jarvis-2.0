package com.jarvis.ai

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * App-private durable snapshots for the deterministic task state machine.
 *
 * The binary format is deliberately small and bounded; it does not deserialize
 * arbitrary Java objects. Writes are fsynced to a sibling temporary file and
 * atomically replaced where the filesystem supports it.
 */
internal class DurableRunStore(private val directory: File) {
    private val lock = Any()

    init {
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create run storage" }
    }

    fun save(snapshot: RunSnapshot) = synchronized(lock) {
        snapshot.validate()
        val target = file(snapshot.id)
        val temporary = File(directory, target.name + ".tmp")
        try {
            FileOutputStream(temporary).use { raw ->
                DataOutputStream(BufferedOutputStream(raw)).use { out ->
                    out.writeInt(MAGIC)
                    out.writeInt(FORMAT_VERSION)
                    out.writeUTF(snapshot.id)
                    out.writeUTF(snapshot.goal)
                    out.writeUTF(snapshot.status.name)
                    out.writeInt(snapshot.currentStepIndex)
                    out.writeLong(snapshot.createdAtEpochMs)
                    out.writeLong(snapshot.updatedAtEpochMs)
                    out.writeNullable(snapshot.failure)

                    out.writeInt(snapshot.steps.size)
                    snapshot.steps.forEach { step ->
                        out.writeUTF(step.id)
                        out.writeUTF(step.title)
                        out.writeUTF(step.capability)
                        out.writeBoolean(step.requiresApproval)
                        out.writeUTF(step.successCriteria)
                        out.writeUTF(step.status.name)
                        out.writeNullable(step.result)
                    }

                    out.writeInt(snapshot.events.size)
                    snapshot.events.forEach { event ->
                        out.writeLong(event.sequence)
                        out.writeUTF(event.type.name)
                        out.writeNullable(event.stepId)
                        out.writeNullable(event.detail)
                        out.writeLong(event.atEpochMs)
                    }
                    out.flush()
                    raw.fd.sync()
                }
            }
            try {
                Files.move(temporary.toPath(), target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Exception) {
            temporary.delete()
            throw e
        }
    }

    fun load(id: String): RunSnapshot? = synchronized(lock) {
        val source = file(id)
        if (!source.isFile) return@synchronized null
        require(source.length() in 12..MAX_FILE_BYTES) { "Saved run has an invalid size" }
        DataInputStream(BufferedInputStream(source.inputStream())).use { input ->
            require(input.readInt() == MAGIC) { "Saved run has an invalid signature" }
            require(input.readInt() == FORMAT_VERSION) { "Unsupported saved-run format" }
            val savedId = input.readUTF()
            require(savedId == id) { "Saved run ID does not match its filename" }
            val goal = input.readUTF().bounded(MAX_GOAL_CHARS)
            val status = RunStatus.valueOf(input.readUTF())
            val current = input.readInt()
            val created = input.readLong()
            val updated = input.readLong()
            val failure = input.readNullable(MAX_FAILURE_CHARS)

            val stepCount = input.readInt()
            require(stepCount in 1..RunSnapshot.MAX_STEPS) { "Invalid saved plan size" }
            val steps = List(stepCount) {
                PlannedStep(
                    id = input.readUTF().bounded(MAX_ID_CHARS),
                    title = input.readUTF().bounded(MAX_TITLE_CHARS),
                    capability = input.readUTF().bounded(MAX_CAPABILITY_CHARS),
                    requiresApproval = input.readBoolean(),
                    successCriteria = input.readUTF().bounded(MAX_CRITERIA_CHARS),
                    status = RunStepStatus.valueOf(input.readUTF()),
                    result = input.readNullable(PlannedStep.MAX_RESULT_CHARS)
                )
            }

            val eventCount = input.readInt()
            require(eventCount in 1..RunSnapshot.MAX_EVENTS) { "Invalid saved event count" }
            val events = List(eventCount) {
                RunEvent(
                    sequence = input.readLong(),
                    type = RunEventType.valueOf(input.readUTF()),
                    stepId = input.readNullable(MAX_ID_CHARS),
                    detail = input.readNullable(MAX_DETAIL_CHARS),
                    atEpochMs = input.readLong()
                )
            }
            require(input.read() == -1) { "Unexpected trailing bytes in saved run" }
            RunSnapshot(savedId, goal, status, steps, current, events, created, updated, failure)
                .also { it.validate() }
        }
    }

    fun list(): List<RunSnapshot> = synchronized(lock) {
        directory.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".run") }
            .sortedBy { it.name }
            .mapNotNull { candidate -> runCatching { load(candidate.name.removeSuffix(".run")) }.getOrNull() }
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        val target = file(id)
        !target.exists() || target.delete()
    }

    private fun file(id: String): File {
        require(id.matches(Regex("[A-Za-z0-9-]{1,80}"))) { "Invalid run ID" }
        val root = directory.canonicalFile
        val target = File(root, "$id.run").canonicalFile
        require(target.parentFile == root) { "Run path escaped storage" }
        return target
    }

    private fun DataOutputStream.writeNullable(value: String?) {
        writeBoolean(value != null)
        if (value != null) writeUTF(value)
    }

    private fun DataInputStream.readNullable(maxChars: Int): String? =
        if (readBoolean()) readUTF().bounded(maxChars) else null

    private fun String.bounded(maxChars: Int): String {
        require(length <= maxChars) { "Saved run field exceeds its limit" }
        return this
    }

    private companion object {
        const val MAGIC = 0x4A52554E // JRUN
        const val FORMAT_VERSION = 1
        const val MAX_FILE_BYTES = 2L * 1024 * 1024
        const val MAX_ID_CHARS = 80
        const val MAX_GOAL_CHARS = 4_000
        const val MAX_TITLE_CHARS = 200
        const val MAX_CAPABILITY_CHARS = 80
        const val MAX_CRITERIA_CHARS = 500
        const val MAX_FAILURE_CHARS = 2_000
        const val MAX_DETAIL_CHARS = 2_000
    }
}
