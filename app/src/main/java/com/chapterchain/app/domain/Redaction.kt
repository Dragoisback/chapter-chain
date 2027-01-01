package com.chapterchain.app.domain

/** Strips credentials and session tokens from anything that goes into a log. */
object Redaction {
    private val JSON_SECRET = Regex(
        "(\"(?:access_token|refresh_token|id_token|password)\"\\s*:\\s*\")[^\"]*(\")",
        RegexOption.IGNORE_CASE,
    )
    private val URL_SECRET = Regex(
        "([?&#](?:code|token|access_token|id_token|refresh_token|state|session_state|nonce|" +
            "code_challenge|code_verifier|password|returnurl|__requestverificationtoken)=)[^&#\\s\"']+",
        RegexOption.IGNORE_CASE,
    )
    private val BEARER = Regex("\\bBearer\\s+[A-Za-z0-9._~+/=-]{8,}", RegexOption.IGNORE_CASE)
    private val JWT = Regex("eyJ[A-Za-z0-9_-]{6,}\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]*")
    private val EMAIL = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}")

    /** [secrets] are exact strings, such as the password in use, removed wherever they appear. */
    fun scrub(text: String, secrets: Collection<String> = emptyList()): String {
        var out = text
        secrets.filter { it.length >= 4 }.forEach { out = out.replace(it, "[redacted]") }
        out = JSON_SECRET.replace(out) { "${it.groupValues[1]}[redacted]${it.groupValues[2]}" }
        out = URL_SECRET.replace(out) { "${it.groupValues[1]}[redacted]" }
        out = BEARER.replace(out, "Bearer [redacted]")
        out = JWT.replace(out, "[token]")
        out = EMAIL.replace(out, "[email]")
        return out
    }
}
