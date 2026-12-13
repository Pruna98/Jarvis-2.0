package com.jarvis.ai

/**
 * Deterministic, side-effect-free state machine for one agent run.
 *
 * Persistence is intentionally delegated to the durable run-store layer that will
 * consume these immutable snapshots. No tool or model call is made from this class.
 */
internal enum class RunStatus { CREATED, RUNNING, WAITING_APPROVAL, PAUSED, SUCCEEDED, FAILED, CANCELLED }
internal enum class RunStepStatus { PENDING, RUNNING, WAITING_APPROVAL, SUCCEEDED, FAILED, SKIPPED }
internal enum class RunEventType { CREATED, STARTED, STEP_STARTED, STEP_SUCCEEDED, APPROVAL_REQUESTED, APPROVAL_GRANTED, APPROVAL_DENIED, PAUSED, RESUMED, FAILED, CANCELLED, COMPLETED }

internal data class PlannedStep(
    val id: String,
    val title: String,
    val capability: String,
    val requiresApproval: Boolean,
    val successCriteria: String,
    val status: RunStepStatus = RunStepStatus.PENDING,
    val result: String? = null
) {
    init {
        require(id.isNotBlank() && id.length <= 80)
        require(title.isNotBlank() && title.length <= 200)
        require(capability.isNotBlank() && capability.length <= 80)
        require(successCriteria.isNotBlank() && successCriteria.length <= 500)
        require(result == null || result.length <= MAX_RESULT_CHARS)
    }

    companion object { const val MAX_RESULT_CHARS = 12_000 }
}

internal data class RunEvent(
    val sequence: Long,
    val type: RunEventType,
    val stepId: String?,
    val detail: String?,
    val atEpochMs: Long
)

internal data class RunSnapshot(
    val id: String,
    val goal: String,
    val status: RunStatus,
    val steps: List<PlannedStep>,
    val currentStepIndex: Int,
    val events: List<RunEvent>,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val failure: String? = null
) {
    val currentStep: PlannedStep?
        get() = steps.getOrNull(currentStepIndex)

    fun validate() {
        require(id.isNotBlank() && id.length <= 80)
        require(goal.isNotBlank() && goal.length <= 4_000)
        require(steps.isNotEmpty() && steps.size <= MAX_STEPS)
        require(steps.map { it.id }.distinct().size == steps.size)
        require(currentStepIndex in 0..steps.size)
        require(events.size <= MAX_EVENTS)
        require(events.map { it.sequence } == events.indices.map { it.toLong() })
        require(updatedAtEpochMs >= createdAtEpochMs)
        require(failure == null || failure.length <= 2_000)
    }

    companion object {
        const val MAX_STEPS = 40
        const val MAX_EVENTS = 500
    }
}

internal sealed class RunTransition {
    data class Accepted(val snapshot: RunSnapshot) : RunTransition()
    data class Rejected(val reason: String) : RunTransition()
}

/** State transitions are explicit; invalid or stale actions fail closed. */
internal object TaskOrchestrator {
    fun create(id: String, goal: String, steps: List<PlannedStep>, now: Long): RunSnapshot {
        require(id.isNotBlank() && goal.isNotBlank())
        require(steps.isNotEmpty() && steps.size <= RunSnapshot.MAX_STEPS)
        require(steps.map { it.id }.distinct().size == steps.size)
        return RunSnapshot(
            id = id,
            goal = goal,
            status = RunStatus.CREATED,
            steps = steps.toList(),
            currentStepIndex = 0,
            events = listOf(RunEvent(0, RunEventType.CREATED, null, null, now)),
            createdAtEpochMs = now,
            updatedAtEpochMs = now
        ).also { it.validate() }
    }

    fun start(run: RunSnapshot, now: Long) = transition(run, now) {
        requireStatus(RunStatus.CREATED, RunStatus.PAUSED)
        copy(status = RunStatus.RUNNING).event(RunEventType.STARTED, null, null, now)
    }

    fun beginCurrentStep(run: RunSnapshot, now: Long) = transition(run, now) {
        requireStatus(RunStatus.RUNNING)
        val step = currentStep ?: error("No pending step")
        check(step.status == RunStepStatus.PENDING) { "Current step is not pending" }
        val updated = steps.toMutableList().also { it[currentStepIndex] = step.copy(status = RunStepStatus.RUNNING) }
        copy(steps = updated).event(RunEventType.STEP_STARTED, step.id, null, now)
    }

    fun requestApproval(run: RunSnapshot, now: Long) = transition(run, now) {
        requireStatus(RunStatus.RUNNING)
        val step = currentStep ?: error("No current step")
        check(step.status == RunStepStatus.RUNNING && step.requiresApproval) { "Approval is not required for this step" }
        val updated = steps.toMutableList().also { it[currentStepIndex] = step.copy(status = RunStepStatus.WAITING_APPROVAL) }
        copy(status = RunStatus.WAITING_APPROVAL, steps = updated)
            .event(RunEventType.APPROVAL_REQUESTED, step.id, null, now)
    }

    fun resolveApproval(run: RunSnapshot, approved: Boolean, now: Long) = transition(run, now) {
        requireStatus(RunStatus.WAITING_APPROVAL)
        val step = currentStep ?: error("No current step")
        check(step.status == RunStepStatus.WAITING_APPROVAL)
        if (!approved) {
            // Keep the step pending so the user can revise the plan and resume;
            // denial must never strand a SKIPPED step at the current cursor.
            val updated = steps.toMutableList().also { it[currentStepIndex] = step.copy(status = RunStepStatus.PENDING, result = "Approval denied; action not executed") }
            copy(status = RunStatus.PAUSED, steps = updated)
                .event(RunEventType.APPROVAL_DENIED, step.id, "Approval denied; no action executed", now)
        } else {
            val updated = steps.toMutableList().also { it[currentStepIndex] = step.copy(status = RunStepStatus.RUNNING) }
            copy(status = RunStatus.RUNNING, steps = updated)
                .event(RunEventType.APPROVAL_GRANTED, step.id, "One-shot approval", now)
        }
    }

    fun completeCurrentStep(run: RunSnapshot, result: String, now: Long) = transition(run, now) {
        requireStatus(RunStatus.RUNNING)
        require(result.length <= PlannedStep.MAX_RESULT_CHARS)
        val step = currentStep ?: error("No current step")
        check(step.status == RunStepStatus.RUNNING) { "Step must be running" }
        val updated = steps.toMutableList().also { it[currentStepIndex] = step.copy(status = RunStepStatus.SUCCEEDED, result = result) }
        val next = currentStepIndex + 1
        val complete = next >= steps.size
        copy(
            steps = updated,
            currentStepIndex = next,
            status = if (complete) RunStatus.SUCCEEDED else RunStatus.RUNNING
        ).event(if (complete) RunEventType.COMPLETED else RunEventType.STEP_SUCCEEDED, step.id, result.take(500), now)
    }

    fun fail(run: RunSnapshot, reason: String, now: Long) = transition(run, now) {
        requireStatus(RunStatus.RUNNING, RunStatus.WAITING_APPROVAL)
        require(reason.isNotBlank() && reason.length <= 2_000)
        val step = currentStep
        val updated = if (step != null && step.status in setOf(RunStepStatus.RUNNING, RunStepStatus.WAITING_APPROVAL)) {
            steps.toMutableList().also { it[currentStepIndex] = step.copy(status = RunStepStatus.FAILED, result = reason.take(PlannedStep.MAX_RESULT_CHARS)) }
        } else steps
        copy(status = RunStatus.FAILED, steps = updated, failure = reason)
            .event(RunEventType.FAILED, step?.id, reason, now)
    }

    fun pause(run: RunSnapshot, now: Long) = transition(run, now) {
        requireStatus(RunStatus.RUNNING)
        copy(status = RunStatus.PAUSED).event(RunEventType.PAUSED, currentStep?.id, null, now)
    }

    fun cancel(run: RunSnapshot, now: Long) = transition(run, now) {
        requireStatus(RunStatus.CREATED, RunStatus.RUNNING, RunStatus.WAITING_APPROVAL, RunStatus.PAUSED)
        copy(status = RunStatus.CANCELLED).event(RunEventType.CANCELLED, currentStep?.id, null, now)
    }

    private fun transition(run: RunSnapshot, now: Long, action: MutableRun.() -> MutableRun): RunTransition = try {
        run.validate()
        check(now >= run.updatedAtEpochMs) { "Stale transition timestamp" }
        val next = action(MutableRun(run)).freeze(now)
        next.validate()
        RunTransition.Accepted(next)
    } catch (e: IllegalArgumentException) {
        RunTransition.Rejected(e.message ?: "Invalid transition")
    } catch (e: IllegalStateException) {
        RunTransition.Rejected(e.message ?: "Invalid transition")
    }

    private class MutableRun(run: RunSnapshot) {
        var id = run.id
        var goal = run.goal
        var status = run.status
        var steps = run.steps
        var currentStepIndex = run.currentStepIndex
        var events = run.events
        var createdAtEpochMs = run.createdAtEpochMs
        var updatedAtEpochMs = run.updatedAtEpochMs
        var failure = run.failure
        val currentStep: PlannedStep? get() = steps.getOrNull(currentStepIndex)

        fun requireStatus(vararg allowed: RunStatus) {
            check(status in allowed) { "Transition not allowed from $status" }
        }

        fun copy(
            status: RunStatus = this.status,
            steps: List<PlannedStep> = this.steps,
            currentStepIndex: Int = this.currentStepIndex,
            failure: String? = this.failure
        ): MutableRun = MutableRun(
            RunSnapshot(id, goal, status, steps, currentStepIndex, events,
                createdAtEpochMs, updatedAtEpochMs, failure)
        )

        fun event(type: RunEventType, stepId: String?, detail: String?, now: Long): MutableRun {
            check(events.size < RunSnapshot.MAX_EVENTS) { "Event limit reached" }
            events = events + RunEvent(events.size.toLong(), type, stepId, detail?.take(2_000), now)
            return this
        }

        fun freeze(now: Long) = RunSnapshot(
            id, goal, status, steps.toList(), currentStepIndex, events.toList(),
            createdAtEpochMs, now, failure
        )
    }
}
