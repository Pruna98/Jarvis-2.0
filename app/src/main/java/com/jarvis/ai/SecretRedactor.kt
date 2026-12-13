package com.jarvis.ai
/** Redacts common credential shapes before tool output returns to the model. */
internal object SecretRedactor {
 private val patterns=listOf(
  Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z ]*PRIVATE KEY-----"""),
  Regex("""\bsk-(?:proj|svcacct|admin|org|or-v1|ant-[A-Za-z0-9]+)-[A-Za-z0-9_\-]{12,}"""),
  Regex("""\bsk-[A-Za-z0-9]{20,}"""),Regex("""\bgsk_[A-Za-z0-9]{16,}"""),
  Regex("""\bAIza[0-9A-Za-z_\-]{20,}"""),Regex("""\bgh[pousr]_[A-Za-z0-9]{20,}"""),
  Regex("""github_pat_[A-Za-z0-9_]{20,}"""),Regex("""\bAKIA[0-9A-Z]{16}\b"""),
  Regex("""\beyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+"""),Regex("""(?i)\bBearer\s+\S+"""))
 private val assignment=Regex("""(?i)\b(api[_-]?key|access[_-]?token|secret|password|passwd|authorization)\b(\s*[=:]\s*)([^\s,;]+)""")
 fun redact(text:String):String{var out=text;patterns.forEach{out=it.replace(out,"[REDACTED]")};return assignment.replace(out){"\${it.groupValues[1]}\${it.groupValues[2]}[REDACTED]"}}
}
