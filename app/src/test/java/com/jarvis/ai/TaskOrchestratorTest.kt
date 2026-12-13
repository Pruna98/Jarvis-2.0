package com.jarvis.ai

import org.junit.Assert.*
import org.junit.Test

class TaskOrchestratorTest {
    private fun plan() = listOf(
        PlannedStep("inspect", "Inspect project", "workspace.read", false, "Files inspected"),
        PlannedStep("patch", "Apply patch", "workspace.write", true, "Patch applied")
    )

    private fun accepted(t: RunTransition): RunSnapshot {
        assertTrue("Expected accepted transition, got $t", t is RunTransition.Accepted)
        return (t as RunTransition.Accepted).snapshot
    }

    @Test fun runRequiresApprovalBeforeProtectedStepAndCompletes() {
        var run = TaskOrchestrator.create("r1", "Fix a bug", plan(), 1)
        run = accepted(TaskOrchestrator.start(run, 2))
        run = accepted(TaskOrchestrator.beginCurrentStep(run, 3))
        run = accepted(TaskOrchestrator.completeCurrentStep(run, "Inspected", 4))
        run = accepted(TaskOrchestrator.beginCurrentStep(run, 5))
        run = accepted(TaskOrchestrator.requestApproval(run, 6))
        assertEquals(RunStatus.WAITING_APPROVAL, run.status)
        run = accepted(TaskOrchestrator.resolveApproval(run, true, 7))
        assertEquals(RunStatus.RUNNING, run.status)
        run = accepted(TaskOrchestrator.completeCurrentStep(run, "Patch applied", 8))
        assertEquals(RunStatus.SUCCEEDED, run.status)
        assertEquals(2, run.steps.count { it.status == RunStepStatus.SUCCEEDED })
    }

    @Test fun deniedApprovalNeverMarksStepSuccessful() {
        var run = TaskOrchestrator.create("r2", "Patch", listOf(plan()[1]), 10)
        run = accepted(TaskOrchestrator.start(run, 11))
        run = accepted(TaskOrchestrator.beginCurrentStep(run, 12))
        run = accepted(TaskOrchestrator.requestApproval(run, 13))
        run = accepted(TaskOrchestrator.resolveApproval(run, false, 14))
        assertEquals(RunStatus.PAUSED, run.status)
        assertEquals(RunStepStatus.PENDING, run.steps.single().status)
        assertFalse(run.steps.single().status == RunStepStatus.SUCCEEDED)
        run = accepted(TaskOrchestrator.start(run, 15))
        run = accepted(TaskOrchestrator.beginCurrentStep(run, 16))
        assertEquals(RunStepStatus.RUNNING, run.steps.single().status)
    }

    @Test fun terminalRunCannotBeCancelledAgain() {
        var run = TaskOrchestrator.create("r3", "Do", listOf(plan()[0]), 20)
        run = accepted(TaskOrchestrator.start(run, 21))
        run = accepted(TaskOrchestrator.beginCurrentStep(run, 22))
        run = accepted(TaskOrchestrator.completeCurrentStep(run, "done", 23))
        val rejected = TaskOrchestrator.cancel(run, 24)
        assertTrue(rejected is RunTransition.Rejected)
    }

    @Test fun staleTimestampIsRejected() {
        val run = TaskOrchestrator.create("r4", "Do", listOf(plan()[0]), 100)
        assertTrue(TaskOrchestrator.start(run, 99) is RunTransition.Rejected)
    }

    @Test fun eventLogAndPlanAreBounded() {
        assertThrows(IllegalArgumentException::class.java) {
            TaskOrchestrator.create("r5", "Do", (1..41).map {
                PlannedStep("s$it", "Step $it", "read", false, "done")
            }, 1)
        }
    }
}
