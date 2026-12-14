package com.jarvis.ai

import android.app.Activity
import android.app.AlertDialog
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal class ToolDenied : Exception("Операция отменена или подтверждение не получено.")

/** Fail closed; a callback from a dismissed or expired dialog cannot approve anything. */
internal object ToolApprovalGate {
    private enum class Decision { WAITING, ACCEPTED, DENIED }

    fun request(activity: Activity, title: String, detail: String, timeoutSeconds: Long = 120): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) return false
        val latch = CountDownLatch(1)
        val decision = AtomicReference(Decision.WAITING)
        val dialog = AtomicReference<AlertDialog?>()
        fun decide(value: Decision) { if (decision.compareAndSet(Decision.WAITING, value)) latch.countDown() }
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) decide(Decision.DENIED)
            else if (decision.get() == Decision.WAITING) {
                dialog.set(AlertDialog.Builder(activity).setTitle(title).setMessage(detail + "\n\nРазрешить действие один раз?")
                    .setNegativeButton("Запретить") { _, _ -> decide(Decision.DENIED) }
                    .setPositiveButton("Разрешить") { _, _ -> decide(Decision.ACCEPTED) }
                    .setOnDismissListener { decide(Decision.DENIED) }.show())
            }
        }
        val allowed = try {
            latch.await(timeoutSeconds, TimeUnit.SECONDS) && decision.get() == Decision.ACCEPTED
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt(); false
        } finally {
            decide(Decision.DENIED)
            activity.runOnUiThread { dialog.getAndSet(null)?.dismiss() }
        }
        return allowed && !activity.isDestroyed && !activity.isFinishing
    }
}
