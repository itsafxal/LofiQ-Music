package com.lofiq.core.security

/**
 * Centralized redaction utilities preventing sensitive tokens, cookies, headers, API keys,
 * signed media query strings, emails, and private UIDs from entering logs or diagnostics.
 */
object SecurityRedactor {

    private const val REDACTED = "[REDACTED]"

    private val AUTH_HEADER_REGEX = Regex(
        """(?i)\b(Authorization|Cookie|Set-Cookie|X-Goog-Visitor-Id|Client-Token)\s*[:=]\s*([^\r\n;]+(?:;[^\r\n]+)*)"""
    )
    private val SAPISID_HASH_REGEX = Regex("""(?i)\b(SAPISIDHASH|Bearer|Token)\s+[A-Za-z0-9._~+/=-]+""")
    private val COOKIE_VALUE_REGEX = Regex(
        """(?i)\b(sp_dc|SAPISID|__Secure-3PSID|__Secure-1PSID|__Secure-3PAPISID|__Secure-1PAPISID|SID|SSID|HSID|APISID|LOGIN_INFO)=([^;\s,&]+)"""
    )
    private val QUERY_SECRET_REGEX = Regex(
        """([?&](?:key|token|access_token|refresh_token|client_secret|sp_dc|sig|lsig|s|n|authuser|passcode|pin|signature|ip)=)([^&\s]+)"""
    )
    private val EMAIL_REGEX = Regex("""([A-Za-z0-9._%+-]{1,2})[A-Za-z0-9._%+-]*@([A-Za-z0-9.-]+\.[A-Za-z]{2,})""")
    private val UID_LABEL_REGEX = Regex("""(?i)\b(UID|userId|hostId|channelId|participantId)\s*[:=]\s*([A-Za-z0-9_-]{4,})""")

    fun redactForLog(input: String?): String {
        if (input.isNullOrEmpty()) return input.orEmpty()
        var result = input
        result = AUTH_HEADER_REGEX.replace(result) { m -> "${m.groupValues[1]}=$REDACTED" }
        result = SAPISID_HASH_REGEX.replace(result) { m -> "${m.groupValues[1]} $REDACTED" }
        result = COOKIE_VALUE_REGEX.replace(result) { m -> "${m.groupValues[1]}=$REDACTED" }
        result = QUERY_SECRET_REGEX.replace(result) { m -> "${m.groupValues[1]}$REDACTED" }
        result = EMAIL_REGEX.replace(result) { m -> "${m.groupValues[1]}***@${m.groupValues[2]}" }
        result = UID_LABEL_REGEX.replace(result) { m -> "${m.groupValues[1]}=${redactIdentifier(m.groupValues[2])}" }
        return result
    }

    fun redactIdentifier(identifier: String?): String {
        val clean = identifier?.trim().orEmpty()
        if (clean.isEmpty()) return ""
        if (clean.length <= 4) return "***"
        return "${clean.take(2)}***${clean.takeLast(2)}"
    }

    fun sanitizeHeaderNames(headers: Map<String, String>): String {
        return headers.keys.sorted().joinToString(", ")
    }
}
