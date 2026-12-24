package com.example.userscripts

/**
 * Clean-room implementation of the public Tampermonkey/Greasemonkey userscript
 * metadata convention (the ==UserScript== header block). Written from the
 * documented format; no third-party code is reproduced here.
 */
data class UserScriptMetadata(
    val name: String,
    val namespace: String = "",
    val version: String = "",
    val description: String = "",
    val author: String = "",
    val matches: List<String> = emptyList(),
    val includes: List<String> = emptyList(),
    val excludes: List<String> = emptyList(),
    val excludeMatches: List<String> = emptyList(),
    val requires: List<String> = emptyList(),
    val resources: List<Pair<String, String>> = emptyList(),
    val connects: List<String> = emptyList(),
    val grants: List<String> = emptyList(),
    val runAt: String = RUN_AT_IDLE,
    val noframes: Boolean = false,
    val updateUrl: String = "",
    val downloadUrl: String = "",
    val hasMetadataBlock: Boolean = false
) {
    companion object {
        const val RUN_AT_START = "document-start"
        const val RUN_AT_END = "document-end"
        const val RUN_AT_IDLE = "document-idle"
    }
}

object UserScriptMetadataParser {

    private val blockRegex = Regex("""//\s*==UserScript==([\s\S]*?)//\s*==/UserScript==""")
    private val tagRegex = Regex("""^//\s*@(\S+)\s*(.*)$""")

    fun parse(code: String, fallbackName: String = "Untitled Script"): UserScriptMetadata {
        val block = blockRegex.find(code)
        val values = mutableMapOf<String, MutableList<String>>()
        if (block != null) {
            for (rawLine in block.groupValues[1].lineSequence()) {
                val match = tagRegex.find(rawLine.trim()) ?: continue
                val key = match.groupValues[1].lowercase()
                val value = match.groupValues[2].trim()
                values.getOrPut(key) { mutableListOf() }.add(value)
            }
        }

        fun single(key: String, default: String = ""): String =
            values[key]?.firstOrNull { it.isNotBlank() } ?: default

        fun list(key: String): List<String> =
            values[key]?.filter { it.isNotBlank() } ?: emptyList()

        val runAt = when (single("run-at").lowercase()) {
            "document-start" -> UserScriptMetadata.RUN_AT_START
            "document-end", "document-body" -> UserScriptMetadata.RUN_AT_END
            else -> UserScriptMetadata.RUN_AT_IDLE
        }

        val resources = list("resource").mapNotNull { entry ->
            val parts = entry.trim().split(Regex("""\s+"""), limit = 2)
            if (parts.size == 2) parts[0] to parts[1] else null
        }

        return UserScriptMetadata(
            name = single("name", fallbackName),
            namespace = single("namespace"),
            version = single("version"),
            description = single("description"),
            author = single("author"),
            matches = list("match"),
            includes = list("include"),
            excludes = list("exclude"),
            excludeMatches = list("exclude-match"),
            requires = list("require"),
            resources = resources,
            connects = list("connect"),
            grants = list("grant"),
            runAt = runAt,
            noframes = values.containsKey("noframes"),
            updateUrl = single("updateurl"),
            downloadUrl = single("downloadurl"),
            hasMetadataBlock = block != null
        )
    }
}

/**
 * URL matching for userscripts: Chrome-style match patterns for @match /
 * @exclude-match, and glob patterns for @include / @exclude.
 * Exclusions always win. A script with no @match and no @include runs
 * everywhere (Tampermonkey behaviour for header-less scripts).
 */
object UserScriptMatcher {

    fun shouldRun(metadata: UserScriptMetadata, url: String, isTopFrame: Boolean = true): Boolean {
        if (metadata.noframes && !isTopFrame) return false
        if (metadata.excludes.any { globMatches(it, url) }) return false
        if (metadata.excludeMatches.any { matchPatternMatches(it, url) }) return false
        val hasPositive = metadata.matches.isNotEmpty() || metadata.includes.isNotEmpty()
        if (!hasPositive) return true
        if (metadata.matches.any { matchPatternMatches(it, url) }) return true
        if (metadata.includes.any { globMatches(it, url) }) return true
        return false
    }

    /** Glob where `*` matches any run of characters; everything else is literal. */
    fun globToRegexSource(glob: String): String =
        glob.split('*').joinToString(".*") { Regex.escape(it) }

    /**
     * Regex source safe for JavaScript RegExp. Kotlin's Regex.escape emits
     * JVM-style \Q...\E quoting, which JS does not understand, so generated
     * page script must use this escaper instead.
     */
    fun jsEscape(literal: String): String {
        val out = StringBuilder(literal.length)
        for (ch in literal) {
            if (ch in ".*+?^$()|[]\\{}") out.append('\\')
            out.append(ch)
        }
        return out.toString()
    }

    fun globToJsRegexSource(glob: String): String =
        glob.split('*').joinToString(".*") { jsEscape(it) }

    fun globMatches(glob: String, url: String): Boolean =
        runCatching { Regex("^${globToRegexSource(glob)}$").matches(url) }.getOrDefault(false)

    /**
     * Converts a match pattern (`scheme://host/path`) to a regex source, or
     * null when the pattern is malformed. Supported forms follow the public
     * Chrome match-pattern spec: `*` scheme (http/https), `*.domain` host,
     * `*` host, and `*` wildcards inside the path.
     */
    fun matchPatternToRegexSource(pattern: String): String? {
        val trimmed = pattern.trim()
        if (trimmed == "<all_urls>") return """^(?:https?|file|ftp)://.*"""
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = trimmed.substring(0, schemeEnd).lowercase()
        val rest = trimmed.substring(schemeEnd + 3)
        val slash = rest.indexOf('/')
        if (slash < 0) return null
        val host = rest.substring(0, slash).lowercase()
        val path = rest.substring(slash)
        if (host.isEmpty()) return null

        val schemeRegex = when (scheme) {
            "*" -> "https?"
            "http", "https", "file", "ftp" -> scheme
            else -> return null
        }
        val hostRegex = when {
            host == "*" -> "[^/]+"
            host.startsWith("*.") -> {
                val domain = host.removePrefix("*.")
                if (domain.isEmpty() || domain.contains('*')) return null
                "(?:[^/]+\\.)?" + jsEscape(domain)
            }
            host.contains('*') -> return null
            else -> jsEscape(host)
        }
        // Path may carry a query in the real URL; match-pattern paths are
        // compared against path+query, so let a trailing * absorb the rest.
        val pathRegex = path.split('*').joinToString(".*") { jsEscape(it) }
        return "^$schemeRegex://$hostRegex(?::\\d+)?$pathRegex$"
    }

    fun matchPatternMatches(pattern: String, url: String): Boolean {
        val source = matchPatternToRegexSource(pattern) ?: return false
        return runCatching { Regex(source, RegexOption.IGNORE_CASE).matches(url) }
            .getOrDefault(false)
    }

    /** True when a @connect entry allows a cross-origin request to [host]. */
    fun connectAllows(connects: List<String>, host: String, pageHost: String): Boolean {
        val target = host.lowercase()
        if (target == pageHost.lowercase()) return true
        // No @connect declared: same-origin only (checked above). Cross-origin
        // requests must be declared so the install review can show them.
        if (connects.isEmpty()) return false
        return connects.any { entry ->
            val allowed = entry.trim().lowercase()
                .substringAfter("://").substringBefore('/').substringBefore(':')
                .removePrefix("*.")
            allowed == "*" || target == allowed || target.endsWith(".$allowed")
        }
    }
}
