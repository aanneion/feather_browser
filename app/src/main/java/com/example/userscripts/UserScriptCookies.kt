package com.example.userscripts

/**
 * Cookie header helpers for GM_cookie.
 *
 * Android's CookieManager.getCookie(url) returns only `name=value` pairs
 * (including HttpOnly cookies, which page JS cannot see). It does not expose
 * domain, path, expiry, Secure, HttpOnly, or SameSite attributes, so parsed
 * cookies carry null attributes rather than invented values.
 */
data class ParsedCookie(val name: String, val value: String)

object UserScriptCookies {

    /** Parses a Cookie header value. Values may themselves contain '='. */
    fun parseCookieHeader(header: String?): List<ParsedCookie> {
        if (header.isNullOrBlank()) return emptyList()
        return header.split(';').mapNotNull { part ->
            val trimmed = part.trim()
            if (trimmed.isEmpty()) return@mapNotNull null
            val eq = trimmed.indexOf('=')
            if (eq <= 0) {
                // A bare token with no '=' is not a cookie pair; skip it
                // instead of guessing a name/value split.
                null
            } else {
                ParsedCookie(
                    name = trimmed.substring(0, eq).trim(),
                    value = trimmed.substring(eq + 1).trim()
                )
            }
        }.filter { it.name.isNotEmpty() }
    }

    /**
     * Builds a Set-Cookie string for CookieManager.setCookie. Only attributes
     * the caller actually supplied are emitted.
     */
    fun buildSetCookie(
        name: String,
        value: String,
        domain: String? = null,
        path: String? = null,
        secure: Boolean = false,
        httpOnly: Boolean = false,
        sameSite: String? = null,
        expirationDateSeconds: Long? = null,
        session: Boolean = false
    ): String {
        require(name.isNotBlank() && name.none { it in ";= \r\n\t" }) { "Invalid cookie name" }
        require(value.none { it in ";\r\n" }) { "Invalid cookie value" }
        require(domain == null || domain.none { it in "; \r\n\t" }) { "Invalid cookie domain" }
        require(path == null || path.none { it in ";\r\n" }) { "Invalid cookie path" }
        require(sameSite == null || sameSite in setOf("Lax", "Strict", "None")) {
            "Invalid SameSite value"
        }
        val parts = mutableListOf("$name=$value")
        if (!domain.isNullOrBlank()) parts += "Domain=$domain"
        parts += "Path=${path?.takeIf { it.isNotBlank() } ?: "/"}"
        if (!session && expirationDateSeconds != null && expirationDateSeconds > 0) {
            parts += "Expires=${httpDate(expirationDateSeconds)}"
        }
        if (secure) parts += "Secure"
        if (httpOnly) parts += "HttpOnly"
        if (!sameSite.isNullOrBlank()) parts += "SameSite=$sameSite"
        return parts.joinToString("; ")
    }

    /** Set-Cookie string that deletes [name] (already expired). */
    fun buildDeleteCookie(name: String, domain: String? = null, path: String? = null): String {
        require(name.isNotBlank() && name.none { it in ";= \r\n\t" }) { "Invalid cookie name" }
        require(domain == null || domain.none { it in "; \r\n\t" }) { "Invalid cookie domain" }
        require(path == null || path.none { it in ";\r\n" }) { "Invalid cookie path" }
        val parts = mutableListOf("$name=", "Path=${path?.takeIf { it.isNotBlank() } ?: "/"}")
        if (!domain.isNullOrBlank()) parts += "Domain=$domain"
        parts += "Expires=Thu, 01 Jan 1970 00:00:00 GMT"
        parts += "Max-Age=0"
        return parts.joinToString("; ")
    }

    private fun httpDate(epochSeconds: Long): String {
        val format = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", java.util.Locale.US)
        format.timeZone = java.util.TimeZone.getTimeZone("GMT")
        return format.format(java.util.Date(epochSeconds * 1000))
    }
}
