package com.crosspaste.bootstrap

import com.crosspaste.net.LanBypassProxySelector
import com.crosspaste.ui.AwtExceptionHandler
import io.github.oshai.kotlinlogging.KotlinLogging
import java.net.ProxySelector
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopBootstrapTest {

    private var originalProxySelector: ProxySelector? = null
    private var originalAwtHandlerProperty: String? = null
    private var originalUncaughtHandler: Thread.UncaughtExceptionHandler? = null
    private var originalGpuCacheLimit: String? = null

    private val gpuCacheLimit = "skiko.gpu.resourceCacheLimit"

    @BeforeTest
    fun snapshotProcessState() {
        originalProxySelector = ProxySelector.getDefault()
        originalAwtHandlerProperty = System.getProperty("sun.awt.exception.handler")
        originalUncaughtHandler = Thread.getDefaultUncaughtExceptionHandler()
        originalGpuCacheLimit = System.getProperty(gpuCacheLimit)
    }

    @AfterTest
    fun restoreProcessState() {
        ProxySelector.setDefault(originalProxySelector)
        originalAwtHandlerProperty?.let { System.setProperty("sun.awt.exception.handler", it) }
            ?: System.clearProperty("sun.awt.exception.handler")
        Thread.setDefaultUncaughtExceptionHandler(originalUncaughtHandler)
        originalGpuCacheLimit?.let { System.setProperty(gpuCacheLimit, it) } ?: System.clearProperty(gpuCacheLimit)
    }

    @Test
    fun `Mac cache profile uses the launcher setting and retains explicit overrides`() {
        System.clearProperty(gpuCacheLimit)
        assertFalse(DesktopBootstrap.configureMacGpuCache(null))
        assertFalse(DesktopBootstrap.configureMacGpuCache("0"))
        assertNull(System.getProperty(gpuCacheLimit))

        assertTrue(DesktopBootstrap.configureMacGpuCache("1"))
        assertEquals("16M", System.getProperty(gpuCacheLimit))

        System.setProperty(gpuCacheLimit, "32M")
        assertFalse(DesktopBootstrap.configureMacGpuCache("1"))
        assertEquals("32M", System.getProperty(gpuCacheLimit))
    }

    @Test
    fun `preStart installs LanBypassProxySelector wrapper`() {
        DesktopBootstrap.preStart(KotlinLogging.logger {})

        val selector = ProxySelector.getDefault()
        assertNotNull(selector, "ProxySelector.getDefault() should not be null after preStart")
        assertTrue(
            selector is LanBypassProxySelector,
            "Expected LanBypassProxySelector, got ${selector::class.java.name}",
        )
    }

    @Test
    fun `preStart sets AWT EDT exception handler system property`() {
        System.clearProperty("sun.awt.exception.handler")

        DesktopBootstrap.preStart(KotlinLogging.logger {})

        assertEquals(
            AwtExceptionHandler::class.java.name,
            System.getProperty("sun.awt.exception.handler"),
        )
    }

    @Test
    fun `preStart installs a default uncaught exception handler`() {
        Thread.setDefaultUncaughtExceptionHandler(null)

        DesktopBootstrap.preStart(KotlinLogging.logger {})

        assertNotNull(
            Thread.getDefaultUncaughtExceptionHandler(),
            "Default uncaught exception handler should be installed",
        )
    }

    @Test
    fun `preStart is idempotent for ProxySelector wrapping`() {
        DesktopBootstrap.preStart(KotlinLogging.logger {})
        val first = ProxySelector.getDefault()

        DesktopBootstrap.preStart(KotlinLogging.logger {})
        val second = ProxySelector.getDefault()

        // LanBypassProxySelector.install() is documented as idempotent —
        // the wrapper should not be nested on a second call.
        assertEquals(
            first,
            second,
            "Repeated preStart calls should not stack additional ProxySelector wrappers",
        )
    }
}
