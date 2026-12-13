package com.jarvis.ai
import android.app.Activity
import android.app.AlertDialog
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
/** Fail-closed one-shot approval. No remembered grants are persisted. */
internal object ToolApprovalGate {
 fun request(activity:Activity,title:String,detail:String,timeoutSeconds:Long=120):Boolean {
  if(Looper.myLooper()==Looper.getMainLooper())return false
  val latch=CountDownLatch(1);val accepted=AtomicBoolean(false)
  activity.runOnUiThread {
   if(activity.isFinishing||activity.isDestroyed)latch.countDown()
   else AlertDialog.Builder(activity).setTitle(title).setMessage(detail+"\n\nРазрешить действие один раз?")
    .setNegativeButton("Запретить"){_,_->accepted.set(false);latch.countDown()}
    .setPositiveButton("Разрешить"){_,_->accepted.set(true);latch.countDown()}
    .setOnCancelListener{accepted.set(false);latch.countDown()}.show()
  }
  return try{latch.await(timeoutSeconds,TimeUnit.SECONDS)&&accepted.get()}catch(_:InterruptedException){Thread.currentThread().interrupt();false}
 }
}
