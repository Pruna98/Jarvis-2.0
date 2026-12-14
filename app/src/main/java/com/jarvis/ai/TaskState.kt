package com.jarvis.ai

/** Immutable state with revision checks: late results cannot revive a terminal task. */
internal data class TaskState(val phase: Phase = Phase.PLANNING, val revision: Long = 0) {
    enum class Phase { PLANNING, RUNNING, WAITING_APPROVAL, PAUSED, CANCELLED, FAILED, COMPLETED }
    fun transition(fromRevision: Long, to: Phase): TaskState {
        if (fromRevision != revision) return this
        val allowed = when (phase) {
            Phase.PLANNING -> setOf(Phase.RUNNING, Phase.CANCELLED, Phase.FAILED)
            Phase.RUNNING -> setOf(Phase.WAITING_APPROVAL, Phase.PAUSED, Phase.CANCELLED, Phase.FAILED, Phase.COMPLETED)
            Phase.WAITING_APPROVAL -> setOf(Phase.RUNNING, Phase.CANCELLED, Phase.FAILED)
            Phase.PAUSED -> setOf(Phase.RUNNING, Phase.CANCELLED, Phase.FAILED)
            else -> emptySet()
        }
        return if (to in allowed) TaskState(to, revision + 1) else this
    }
}
