package com.music.bitchord.data

/**
 * What a line kept for Copy Log may not carry, taken out before it is kept.
 *
 * Copy Log goes into public bug reports, and the lines it holds carry secrets:
 * stream URLs sign their query strings and some put the listener's IP address
 * in them, modules print whatever their APIs answer, and a session token
 * pasted anywhere is as good as a password. Values go and names stay, so
 * `?expire=…&ip=…&sig=…` still says which kind of URL it was. Logcat, which only
 * a debug build writes to, still gets the line as it was.
 */
internal object LogRedaction {
    fun redact(message: String): String {
        var text = HEADER_SECRET.replace(message) { "${it.groupValues[1]}…" }
        text = QUERY_VALUE.replace(text) { "${it.groupValues[1]}=…" }
        text = BEARER.replace(text) { "${it.groupValues[1]}…" }
        text = SECRET_FIELD.replace(text) { match ->
            match.groupValues[1] + if (match.groupValues[2].startsWith('"')) "\"…\"" else "…"
        }
        // A long run of letters and digits is a token, a key or a signature.
        // Paths and class names are split by '/' and '.', so they stay.
        return LONG_TOKEN.replace(text) { match ->
            val run = match.value
            if (run.any(Char::isDigit) && run.any(Char::isLetter)) "…(${run.length} chars)" else run
        }
    }

    private val HEADER_SECRET =
        Regex("""(?im)^(\s*(?:cookie|set-cookie|authorization|x-api-key)\s*:\s*).+$""")

    private val QUERY_VALUE = Regex("""([?&][\w.\-\[\]%]+)=[^&#\s"'<>]*""")

    private val BEARER = Regex("""(?i)\b(bearer\s+)[\w.~+/=-]+""")

    private val SECRET_FIELD = Regex(
        """(?i)("?\b(?:access_?token|refresh_?token|id_?token|auth_?token|token|password|passwd|secret|""" +
            """client_?secret|api_?key|authorization|cookie|sapisid|session_?id|sig|signature)\b"?\s*[:=]\s*)""" +
            """("(?:[^"\\]|\\.)*"|[^\s,;&}\])]+)""",
    )

    private val LONG_TOKEN = Regex("""[A-Za-z0-9_+=-]{40,}""")
}
