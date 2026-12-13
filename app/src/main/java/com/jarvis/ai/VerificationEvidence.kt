package com.jarvis.ai
import java.io.File
import java.security.MessageDigest
/** Build evidence derives from process exit status and actual APK bytes. */
internal data class VerificationReceipt(val task:String,val exitCode:Int,val artifactPath:String?,val artifactSha256:String?,val verifiedAtEpochMs:Long,val sourceRevision:String?){
 val passed:Boolean get()=exitCode==0&&artifactPath!=null&&artifactSha256!=null
}
internal object VerificationEvidence {
 fun buildReceipt(rootDir:File,task:String,exitCode:Int,relativeArtifact:String,revision:String?=null):VerificationReceipt {
  val root=rootDir.canonicalFile;val artifact=File(root,relativeArtifact).canonicalFile
  require(artifact.path.startsWith(root.path+File.separator)){"Artifact outside project"}
  val valid=exitCode==0&&artifact.isFile&&artifact.length()>0
  return VerificationReceipt(task,exitCode,if(valid)artifact.relativeTo(root).invariantSeparatorsPath else null,if(valid)hash(artifact) else null,System.currentTimeMillis(),revision)
 }
 fun isCurrent(receipt:VerificationReceipt,currentRevision:String?)=receipt.passed&&(receipt.sourceRevision==null||receipt.sourceRevision==currentRevision)
 private fun hash(file:File):String{val md=MessageDigest.getInstance("SHA-256");file.inputStream().buffered().use{input->val b=ByteArray(1048576);while(true){val n=input.read(b);if(n<0)break;md.update(b,0,n)}};return md.digest().joinToString(""){"%02x".format(it)}}
}
