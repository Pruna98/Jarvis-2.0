package com.jarvis.ai
import android.app.ActivityManager
import android.content.Context
import android.os.StatFs
/** Conservative GGUF admission check; not a guarantee of runtime fit. */
internal object DeviceResourcePolicy {
 data class Snapshot(val totalRam:Long,val availableRam:Long,val freeStorage:Long,val arm64:Boolean)
 data class Assessment(val allowed:Boolean,val estimatedBytes:Long,val snapshot:Snapshot,val reason:String?)
 fun snapshot(context:Context):Snapshot {
  val mem=ActivityManager.MemoryInfo()
  (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mem)
  return Snapshot(mem.totalMem,mem.availMem,StatFs(context.filesDir.path).availableBytes,android.os.Build.SUPPORTED_ABIS.any{it=="arm64-v8a"})
 }
 fun assess(context:Context,modelBytes:Long,contextTokens:Int=4096):Assessment {
  require(modelBytes>0){"Некорректный размер GGUF."};require(contextTokens in 512..8192){"Контекст вне безопасного диапазона."}
  val s=snapshot(context);val estimate=modelBytes+2L*1024*1024*1024+contextTokens.toLong()*96L*1024
  val reason=when {
   !s.arm64 -> "Требуется ABI arm64-v8a."
   s.availableRam<estimate -> "Недостаточно RAM: ориентировочно требуется "+(estimate/1048576)+" МБ, доступно "+(s.availableRam/1048576)+" МБ."
   s.totalRam<estimate*5/4 -> "Общий объём RAM недостаточен для безопасного запуска."
   else -> null
  }
  return Assessment(reason==null,estimate,s,reason)
 }
}
