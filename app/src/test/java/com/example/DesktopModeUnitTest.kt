package com.example

import com.example.ui.components.desktopUserAgent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopModeUnitTest {

    @Test
    fun desktopUa_carriesWebViewChromeMajor() {
        val defaultUa = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.6778.39 Mobile Safari/537.36"
        val desktop = desktopUserAgent(defaultUa)
        assertTrue(desktop.contains("X11; Linux x86_64"))
        assertTrue(desktop.contains("Chrome/131.0.0.0"))
        assertTrue(!desktop.contains("Mobile"))
        assertTrue(!desktop.contains("Android"))
    }

    @Test
    fun desktopUa_fallsBackWhenVersionUnknown() {
        assertTrue(desktopUserAgent(null).contains("Chrome/128.0.0.0"))
        assertTrue(desktopUserAgent("custom").contains("Chrome/128.0.0.0"))
    }
}
