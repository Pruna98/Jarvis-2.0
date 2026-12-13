package com.jarvis.ai
import org.junit.Assert.*
import org.junit.Test
class VerificationEvidenceTest {
 @Test fun noArtifactCannotPass(){assertFalse(VerificationReceipt("assembleDebug",0,null,null,1,null).passed)}
 @Test fun changedRevisionMakesReceiptStale(){val r=VerificationReceipt("assembleDebug",0,"app.apk","a".repeat(64),1,"old");assertTrue(r.passed);assertFalse(VerificationEvidence.isCurrent(r,"new"))}
 @Test fun redactKnownCredentialShapes(){val v=SecretRedactor.redact("Authorization: Bearer abcdefghijklmnop and sk-proj-abcdefghijklmnop");assertFalse(v.contains("abcdefghijklmnop"))}
}
