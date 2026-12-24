package com.example.userscripts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserScriptUnitTest {

    private val sample = """
        // ==UserScript==
        // @name         Cookie Export
        // @namespace    feather.test
        // @version      1.2.3
        // @description  Exports cookies
        // @author       Xi
        // @match        *://*.example.com/*
        // @match        https://example.org/path/*
        // @include      *://*.example.net/*
        // @exclude      *://*.example.com/private/*
        // @exclude-match *://ads.example.com/*
        // @connect      api.example.com
        // @grant        GM_cookie
        // @grant        GM_download
        // @run-at       document-start
        // @noframes
        // @require      https://cdn.example.com/lib.js
        // @resource     logo https://example.com/logo.png
        // @updateURL    https://example.com/script.meta.js
        // @downloadURL  https://example.com/script.user.js
        // ==/UserScript==
        console.log('hi');
    """.trimIndent()

    @Test
    fun parser_readsAllMetadata() {
        val meta = UserScriptMetadataParser.parse(sample)
        assertTrue(meta.hasMetadataBlock)
        assertEquals("Cookie Export", meta.name)
        assertEquals("feather.test", meta.namespace)
        assertEquals("1.2.3", meta.version)
        assertEquals("Exports cookies", meta.description)
        assertEquals("Xi", meta.author)
        assertEquals(2, meta.matches.size)
        assertEquals(listOf("*://*.example.net/*"), meta.includes)
        assertEquals(listOf("*://*.example.com/private/*"), meta.excludes)
        assertEquals(listOf("*://ads.example.com/*"), meta.excludeMatches)
        assertEquals(listOf("api.example.com"), meta.connects)
        assertEquals(listOf("GM_cookie", "GM_download"), meta.grants)
        assertEquals(UserScriptMetadata.RUN_AT_START, meta.runAt)
        assertTrue(meta.noframes)
        assertEquals(listOf("https://cdn.example.com/lib.js"), meta.requires)
        assertEquals(listOf("logo" to "https://example.com/logo.png"), meta.resources)
        assertEquals("https://example.com/script.meta.js", meta.updateUrl)
        assertEquals("https://example.com/script.user.js", meta.downloadUrl)
    }

    @Test
    fun parser_defaultsWithoutHeader() {
        val meta = UserScriptMetadataParser.parse("console.log(1)", fallbackName = "Local")
        assertFalse(meta.hasMetadataBlock)
        assertEquals("Local", meta.name)
        assertEquals(UserScriptMetadata.RUN_AT_IDLE, meta.runAt)
        assertTrue(meta.matches.isEmpty())
        // Header-less scripts run everywhere.
        assertTrue(UserScriptMatcher.shouldRun(meta, "https://anything.example/page"))
    }

    @Test
    fun parser_runAtVariants() {
        fun runAt(value: String) = UserScriptMetadataParser.parse(
            "// ==UserScript==\n// @run-at $value\n// ==/UserScript=="
        ).runAt
        assertEquals(UserScriptMetadata.RUN_AT_START, runAt("document-start"))
        assertEquals(UserScriptMetadata.RUN_AT_END, runAt("document-end"))
        assertEquals(UserScriptMetadata.RUN_AT_END, runAt("document-body"))
        assertEquals(UserScriptMetadata.RUN_AT_IDLE, runAt("document-idle"))
        assertEquals(UserScriptMetadata.RUN_AT_IDLE, runAt("context-menu"))
        assertEquals(UserScriptMetadata.RUN_AT_IDLE, runAt("bogus"))
    }

    @Test
    fun matcher_matchPatterns() {
        val meta = UserScriptMetadataParser.parse(sample)
        assertTrue(UserScriptMatcher.shouldRun(meta, "https://example.com/home"))
        assertTrue(UserScriptMatcher.shouldRun(meta, "http://www.example.com/a/b?x=1"))
        assertTrue(UserScriptMatcher.shouldRun(meta, "https://example.org/path/page"))
        assertTrue(UserScriptMatcher.shouldRun(meta, "https://sub.example.net/anything"))
        assertFalse(UserScriptMatcher.shouldRun(meta, "https://example.org/other"))
        assertFalse(UserScriptMatcher.shouldRun(meta, "https://notexample.com/"))
        assertFalse(UserScriptMatcher.shouldRun(meta, "https://example.com.evil.com/"))
    }

    @Test
    fun matcher_excludesWinAndNoframes() {
        val meta = UserScriptMetadataParser.parse(sample)
        assertFalse(UserScriptMatcher.shouldRun(meta, "https://www.example.com/private/secret"))
        assertFalse(UserScriptMatcher.shouldRun(meta, "https://ads.example.com/banner"))
        assertFalse(
            UserScriptMatcher.shouldRun(meta, "https://example.com/", isTopFrame = false)
        )
    }

    @Test
    fun matcher_allUrlsAndMalformed() {
        assertTrue(UserScriptMatcher.matchPatternMatches("<all_urls>", "https://a.b/c"))
        assertTrue(UserScriptMatcher.matchPatternMatches("*://*/*", "http://a.b/c"))
        assertFalse(UserScriptMatcher.matchPatternMatches("not a pattern", "https://a.b/"))
        assertFalse(UserScriptMatcher.matchPatternMatches("https://", "https://a.b/"))
        assertNull(UserScriptMatcher.matchPatternToRegexSource("gopher://a.b/*"))
        assertNotNull(UserScriptMatcher.matchPatternToRegexSource("https://*.a.b/*"))
    }

    @Test
    fun matcher_connectRules() {
        assertFalse(UserScriptMatcher.connectAllows(emptyList(), "api.other.com", "example.com"))
        assertTrue(UserScriptMatcher.connectAllows(emptyList(), "example.com", "example.com"))
        assertTrue(
            UserScriptMatcher.connectAllows(listOf("api.example.com"), "example.com", "example.com")
        )
        assertTrue(
            UserScriptMatcher.connectAllows(
                listOf("example.com"), "api.example.com", "other.com"
            )
        )
        assertTrue(UserScriptMatcher.connectAllows(listOf("*"), "anything.com", "other.com"))
        assertFalse(
            UserScriptMatcher.connectAllows(listOf("api.example.com"), "evil.com", "other.com")
        )
    }

    @Test
    fun engine_buildsCombinedScriptWithGmApi() {
        val combined = UserScriptEngine.buildCombinedScript(
            listOf(
                PreparedUserScript(
                    id = 7,
                    code = sample,
                    token = "deadbeef",
                    requireSources = listOf("window.__lib = 1;"),
                    resources = mapOf("logo" to ("image/png" to "aGVsbG8="))
                )
            )
        )
        assertNotNull(combined)
        val js = combined!!
        assertTrue(js.contains("GM_cookie"))
        assertTrue(js.contains("GM_xmlhttpRequest"))
        assertTrue(js.contains("xmlHttpRequest"))
        assertTrue(js.contains("registerMenuCommand"))
        assertTrue(js.contains("window.__lib = 1;"))
        assertTrue(js.contains("deadbeef"))
        assertTrue(js.contains("Cookie Export"))
        assertNull(UserScriptEngine.buildCombinedScript(emptyList()))
    }

    @Test
    fun engine_preservesTrickyScriptCode() {
        val tricky = """
            // ==UserScript==
            // @name         Tricky "quoted" \ name
            // @match        *://*/*
            // ==/UserScript==
            var s = "</script><script>alert('x')</script>";
            var u = "héllo → 世界 \u2028 line";
            var q = 'it\'s "fine" \\ done';
        """.trimIndent()
        val js = UserScriptEngine.buildCombinedScript(
            listOf(PreparedUserScript(id = 1, code = tricky, token = "tok"))
        )!!
        // User code is embedded verbatim (document-start JS is not HTML).
        assertTrue(js.contains("""var s = "</script>"""))
        assertTrue(js.contains("héllo → 世界"))
        // Metadata strings are quoted/escaped, not raw.
        assertTrue(js.contains("""Tricky \"quoted\" \\ name"""))
    }

    @Test
    fun engine_quoteEscapes() {
        assertEquals("\"a\\\"b\"", UserScriptEngine.quote("a\"b"))
        assertEquals("\"a\\\\b\"", UserScriptEngine.quote("a\\b"))
        assertEquals("\"\\u003c/script\\u003e\"", UserScriptEngine.quote("</script>"))
        assertEquals("\"line\\nbreak\"", UserScriptEngine.quote("line\nbreak"))
        assertEquals("\"\\u2028\"", UserScriptEngine.quote("\u2028"))
    }

    @Test
    fun engine_jsRegexSourcesAreNotJvmQuoted() {
        // JS RegExp cannot parse JVM \Q...\E quoting; generated sources must
        // use backslash escaping instead, or @match would never match in-page.
        val js = UserScriptEngine.buildCombinedScript(
            listOf(PreparedUserScript(id = 3, code = sample, token = "tok"))
        )!!
        assertFalse(js.contains("\\Q"))
        assertTrue(js.contains("example\\\\.com"))
        assertEquals("a\\.b\\*c", UserScriptMatcher.jsEscape("a.b*c"))
    }

    @Test
    fun cookies_parseHeader() {
        assertEquals(emptyList<ParsedCookie>(), UserScriptCookies.parseCookieHeader(null))
        assertEquals(emptyList<ParsedCookie>(), UserScriptCookies.parseCookieHeader(""))
        assertEquals(
            listOf(ParsedCookie("session", "abc123"), ParsedCookie("theme", "dark")),
            UserScriptCookies.parseCookieHeader("session=abc123; theme=dark")
        )
        // Values may contain '=' (base64 padding, JWT-like payloads).
        assertEquals(
            listOf(ParsedCookie("token", "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0=")),
            UserScriptCookies.parseCookieHeader("token=eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0=")
        )
        assertEquals(
            listOf(ParsedCookie("a", ""), ParsedCookie("b", "2")),
            UserScriptCookies.parseCookieHeader("a=; stray; b=2;")
        )
    }

    @Test
    fun cookies_buildSetAndDelete() {
        val set = UserScriptCookies.buildSetCookie(
            name = "session",
            value = "abc",
            domain = ".example.com",
            path = "/app",
            secure = true,
            httpOnly = true,
            sameSite = "Lax",
            expirationDateSeconds = 1893456000 // 2030-01-01T00:00:00Z
        )
        assertTrue(set.startsWith("session=abc"))
        assertTrue(set.contains("Domain=.example.com"))
        assertTrue(set.contains("Path=/app"))
        assertTrue(set.contains("Secure"))
        assertTrue(set.contains("HttpOnly"))
        assertTrue(set.contains("SameSite=Lax"))
        assertTrue(set.contains("Expires=Tue, 01 Jan 2030 00:00:00 GMT"))

        val sessionOnly = UserScriptCookies.buildSetCookie(
            name = "s", value = "v", expirationDateSeconds = 1893456000, session = true
        )
        assertFalse(sessionOnly.contains("Expires="))
        assertTrue(sessionOnly.contains("Path=/"))

        val delete = UserScriptCookies.buildDeleteCookie("session", domain = ".example.com")
        assertTrue(delete.startsWith("session="))
        assertTrue(delete.contains("Max-Age=0"))
        assertTrue(delete.contains("Expires=Thu, 01 Jan 1970 00:00:00 GMT"))
    }

    @Test
    fun versions_compare() {
        assertTrue(UserScriptManager.compareVersions("1.2.1", "1.2.0") > 0)
        assertTrue(UserScriptManager.compareVersions("1.10", "1.9") > 0)
        assertEquals(0, UserScriptManager.compareVersions("1.0", "1.0.0"))
        assertTrue(UserScriptManager.compareVersions("1.0", "2.0") < 0)
        assertTrue(UserScriptManager.compareVersions("2.0", "") > 0)
    }
}
