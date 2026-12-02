package com.crosspaste.bootstrap

import com.crosspaste.app.AppFileType
import com.crosspaste.config.migrateAppInstanceIdIfNeeded
import com.crosspaste.net.LanBypassProxySelector
import com.crosspaste.path.AppPathProvider
import com.crosspaste.presist.FilePersist
import com.crosspaste.presist.OneFilePersist
import com.crosspaste.ui.AwtExceptionHandler
import com.sun.jna.NativeLibrary
import com.sun.jna.Platform
import io.github.oshai.kotlinlogging.KLogger

/**
 * Orchestrates process-wide bootstrap steps for the desktop entrypoint.
 *
 * Bootstrap is split into two phases by timing constraint. Each step lives
 * in the phase whose preconditions match its requirements; the doc on each
 * phase records what must NOT yet have happened by the time it runs. Add
 * new steps to whichever phase fits, alongside a comment naming the
 * subsystem that forces the phase choice.
 */
object DesktopBootstrap {

    private const val M_MMAP_THRESHOLD = -3
    private const val NATIVE_MMAP_THRESHOLD_BYTES = 128 * 1024
    private const val SKIKO_GPU_CACHE_LIMIT = "skiko.gpu.resourceCacheLimit"

    /**
     * Phase 1 — runs from `CrossPaste.bootstrap()`, the first call in
     * `main()`, before any further class loading. Anything that must
     * complete before Compose / skiko / AWT classes get touched belongs
     * here. A failure is reported through [StartupFailure].
     */
    fun preClassLoad(
        appPathProvider: AppPathProvider,
        metadataFilePersist: OneFilePersist,
        configFilePersist: OneFilePersist,
    ) {
        // skiko / compose / sun.java2d / sun.awt overrides — must precede
        // the first reference to any Compose or AWT class.
        JvmSystemPropertiesOverride.apply(
            FilePersist.createOneFilePersist(
                appPathProvider.resolve(JvmSystemPropertiesOverride.FILE_NAME, AppFileType.USER),
            ),
        )
        // Legacy appInstanceId migration touches config files only; must
        // run before AppMetadataRepository / DesktopConfigManager read them.
        migrateAppInstanceIdIfNeeded(metadataFilePersist, configFilePersist)
    }

    /**
     * Phase 2 — runs first thing in `main()`, before `initModule()` /
     * `startApplication()` / the Compose `application { }` launch. All
     * JVM-wide hooks that must precede any HttpClient request, AWT
     * EventQueue initialisation, or worker thread spawn belong here.
     */
    fun preStart(logger: KLogger) {
        // Wrap the JVM ProxySelector so Ktor CIO bypasses the user's system
        // proxy for LAN sync — must run before any HttpClient construction.
        LanBypassProxySelector.install()
        // Route AWT EDT exceptions through our handler — must precede AWT
        // EventQueue init (Toolkit.getDefaultToolkit() / Compose application).
        System.setProperty("sun.awt.exception.handler", AwtExceptionHandler::class.java.name)
        // Catch-all for threads that don't set their own handler. Order-
        // agnostic, but kept here so all process-wide hooks live together.
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            logger.error(throwable) { "Uncaught exception in thread: $thread" }
        }
    }

    internal fun configureGuiMemory(logger: KLogger) {
        if (Platform.isMac() && Platform.isARM() && Platform.is64Bit()) {
            if (configureMacGpuCache(System.getenv("MallocSpaceEfficient"))) {
                logger.info { "macOS GPU resource cache limited to 16 MiB" }
            }
        }
        configureLinuxAllocator(logger)
    }

    internal fun configureMacGpuCache(allocatorMode: String?): Boolean {
        // The launcher sets the native allocator before the JVM starts. Set the
        // matching graphics default before Skiko reads its system properties.
        if (allocatorMode != "1" || System.getProperty(SKIKO_GPU_CACHE_LIMIT) != null) return false
        System.setProperty(SKIKO_GPU_CACHE_LIMIT, "16M")
        return true
    }

    private fun configureLinuxAllocator(logger: KLogger) {
        if (!Platform.isLinux() || System.getenv("MALLOC_MMAP_THRESHOLD_") != null) return
        val glibcTunables = System.getenv("GLIBC_TUNABLES")?.split(':')
        if (glibcTunables?.any { it.startsWith("glibc.malloc.mmap_threshold=") } == true) return

        // glibc can raise this threshold after freeing image buffers. Keep the initial
        // threshold so later large buffers can return their pages when released.
        runCatching {
            val libc = NativeLibrary.getInstance(Platform.C_LIBRARY_NAME)
            libc.getFunction("gnu_get_libc_version")
            libc.getFunction("mallopt").invokeInt(arrayOf(M_MMAP_THRESHOLD, NATIVE_MMAP_THRESHOLD_BYTES))
        }.onSuccess { applied ->
            if (applied == 1) logger.info { "Linux native mmap threshold set to $NATIVE_MMAP_THRESHOLD_BYTES bytes" }
        }.onFailure { logger.debug(it) { "Linux native allocation defaults retained" } }
    }
}
