package com.crosspaste.app

import com.crosspaste.config.DesktopConfigManager
import com.crosspaste.path.AppPathProvider
import com.crosspaste.platform.Platform
import com.crosspaste.presist.FilePersist
import com.crosspaste.utils.getAppEnvUtils
import com.crosspaste.utils.getSystemProperty
import io.github.oshai.kotlinlogging.KLogger
import io.github.oshai.kotlinlogging.KotlinLogging
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

class DesktopAppStartUpService(
    appLaunchState: DesktopAppLaunchState,
    appPathProvider: AppPathProvider,
    configManager: DesktopConfigManager,
    platform: Platform,
) : AppStartUpService {

    private val appEnvUtils = getAppEnvUtils()

    private val isProduction = appEnvUtils.isProduction()

    private val appStartUpService: AppStartUpService =
        if (platform.isMacos()) {
            MacAppStartUpService(configManager, appPathProvider, platform.arch, getSystemProperty().get("mac.bundleID"))
        } else if (platform.isWindows()) {
            WindowsAppStartUpService(appLaunchState, appPathProvider, configManager)
        } else if (platform.isLinux()) {
            LinuxAppStartUpService(appPathProvider, configManager)
        } else {
            throw IllegalStateException("Unsupported platform: $platform")
        }

    override fun followConfig() {
        if (isProduction) {
            appStartUpService.followConfig()
        }
    }

    override fun isAutoStartUp(): Boolean =
        if (isProduction) {
            appStartUpService.isAutoStartUp()
        } else {
            false
        }

    override fun makeAutoStartUp() {
        if (isProduction) {
            appStartUpService.makeAutoStartUp()
        }
    }

    override fun removeAutoStartUp() {
        if (isProduction) {
            appStartUpService.removeAutoStartUp()
        }
    }
}

class MacAppStartUpService(
    private val configManager: DesktopConfigManager,
    appPathProvider: AppPathProvider,
    architecture: String,
    private val bundleId: String,
) : AppStartUpService {

    private val logger: KLogger = KotlinLogging.logger {}

    private val plistPath = appPathProvider.userHome.resolve("Library/LaunchAgents/$bundleId.plist")

    private val executable = appPathProvider.pasteAppPath.resolve("Contents/MacOS/CrossPaste").toString()

    private val useSpaceEfficientAllocator = architecture == "aarch64" || architecture == "arm64"

    override fun followConfig() {
        if (configManager.getCurrentConfig().enableAutoStartUp) {
            makeAutoStartUp()
        } else {
            removeAutoStartUp()
        }
    }

    override fun isAutoStartUp(): Boolean = plistPath.toFile().exists()

    override fun makeAutoStartUp() {
        runCatching {
            val path = plistPath.toNioPath()
            val newPlist = if (useSpaceEfficientAllocator) Files.notExists(path, NOFOLLOW_LINKS) else !isAutoStartUp()
            val legacy = launchAgentPlist(executable)
            if (newPlist) {
                logger.info { "Make auto startup" }
            } else {
                if (!useSpaceEfficientAllocator || !Files.isRegularFile(path, NOFOLLOW_LINKS)) return@runCatching
                val original = legacy.encodeToByteArray()
                // Match the exact previous template, including the current executable path.
                val matches =
                    Files.newInputStream(path, NOFOLLOW_LINKS).use {
                        it.readNBytes(original.size + 1).contentEquals(original)
                    }
                if (!matches) return@runCatching
                logger.info { "Update auto startup allocator environment" }
            }
            val contents = if (useSpaceEfficientAllocator) spaceEfficientLaunchAgentPlist() else legacy
            FilePersist.createOneFilePersist(plistPath).saveBytes(contents.encodeToByteArray())
        }.onFailure { e ->
            logger.error(e) { "Failed to make auto startup" }
        }
    }

    private fun launchAgentPlist(program: String): String =
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
        <plist version="1.0">
        <dict>
            <key>Label</key>
            <string>$bundleId</string>
            <key>ProgramArguments</key>
            <array>
                <string>$program</string>
                <string>--minimize</string>
            </array>
            <key>RunAtLoad</key>
            <true/>
        </dict>
        </plist>
        """.trimIndent()

    private fun spaceEfficientLaunchAgentPlist(): String {
        val program =
            executable
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
        return launchAgentPlist(program).replace(
            "\n</dict>",
            "\n" +
                """
                |    <key>EnvironmentVariables</key>
                |    <dict>
                |        <key>MallocSpaceEfficient</key>
                |        <string>1</string>
                |    </dict>
                |</dict>
                """.trimMargin(),
        )
    }

    override fun removeAutoStartUp() {
        runCatching {
            if (isAutoStartUp()) {
                logger.info { "Remove auto startup" }
                plistPath.toFile().delete()
            }
        }.onFailure { e ->
            logger.error(e) { "Failed to remove auto startup" }
        }
    }
}

class WindowsAppStartUpService(
    appLaunchState: DesktopAppLaunchState,
    appPathProvider: AppPathProvider,
    private val configManager: DesktopConfigManager,
) : AppStartUpService {

    companion object {
        const val PFN = "ShenzhenCompileFutureTech.CrossPaste_gphsk9mrjnczc"
    }

    private val logger: KLogger = KotlinLogging.logger {}

    private val isMicrosoftStore = appLaunchState.installFrom == MICROSOFT_STORE

    private val appExePath =
        appPathProvider.pasteAppPath
            .resolve("bin")
            .resolve("CrossPaste.exe")

    private val microsoftStartup = "explorer.exe shell:appsFolder\\$PFN!$AppName"

    private fun getRegValue(): String =
        if (isMicrosoftStore) {
            microsoftStartup
        } else {
            appExePath.toString()
        }

    override fun followConfig() {
        if (configManager.getCurrentConfig().enableAutoStartUp) {
            makeAutoStartUp()
        } else {
            removeAutoStartUp()
        }
    }

    override fun isAutoStartUp(): Boolean {
        val command =
            listOf(
                "reg",
                "query",
                "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run",
                "/v",
                AppName,
            )

        runCatching {
            val process =
                ProcessBuilder()
                    .command(command)
                    .start()

            val result =
                process.inputStream.bufferedReader().use { reader ->
                    reader.lineSequence().firstOrNull { it.contains("REG_SZ") }
                }
            process.waitFor()

            if (result != null) {
                val registryValue = result.substringAfter("REG_SZ").trim()
                if (registryValue.equals(getRegValue(), ignoreCase = true)) {
                    logger.info { "$AppName is set to start on boot with the correct path." }
                    return true
                } else {
                    logger.info { "$AppName is set to start on boot with the path is not current path." }
                    return false
                }
            }
        }.onFailure { e ->
            logger.error(e) { "Failed to check if $AppName is set to start on boot." }
        }
        logger.info { "$AppName is not set to start on boot." }
        return false
    }

    override fun makeAutoStartUp() {
        runCatching {
            if (!isAutoStartUp()) {
                val command =
                    listOf(
                        "reg",
                        "add",
                        "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run",
                        "/v",
                        AppName,
                        "/d",
                        getRegValue(),
                        "/f",
                    )
                val process =
                    ProcessBuilder()
                        .command(command)
                        .redirectErrorStream(true)
                        .start()

                process.inputStream.bufferedReader().use { it.readText() }
                val exitCode = process.waitFor()

                if (exitCode == 0) {
                    logger.info { "Command executed successfully: $command" }
                } else {
                    logger.warn { "Command exited with code $exitCode: ${command.joinToString(" ")}" }
                }
            }
        }.onFailure { e ->
            logger.error(e) { "Failed to make auto startup" }
        }
    }

    override fun removeAutoStartUp() {
        runCatching {
            if (isAutoStartUp()) {
                val command =
                    listOf(
                        "reg",
                        "delete",
                        "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run",
                        "/v",
                        AppName,
                        "/f",
                    )

                val process =
                    ProcessBuilder()
                        .command(command)
                        .redirectErrorStream(true)
                        .start()

                process.inputStream.bufferedReader().use { it.readText() }
                val exitCode = process.waitFor()

                if (exitCode == 0) {
                    logger.info { "Auto startup removed successfully for $AppName" }
                } else {
                    logger.warn { "Command exited with code $exitCode: ${command.joinToString(" ")}" }
                }
            }
        }.onFailure { e ->
            logger.error(e) { "Failed to remove auto startup" }
        }
    }
}

class LinuxAppStartUpService(
    private val appPathProvider: AppPathProvider,
    private val configManager: DesktopConfigManager,
) : AppStartUpService {

    private val logger: KLogger = KotlinLogging.logger {}

    private val desktopFile = "crosspaste.desktop"

    private val filePersist = FilePersist

    private val appExePath =
        appPathProvider.pasteAppPath
            .resolve("bin")
            .resolve("crosspaste")

    override fun followConfig() {
        if (configManager.getCurrentConfig().enableAutoStartUp) {
            makeAutoStartUp()
        } else {
            removeAutoStartUp()
        }
    }

    override fun isAutoStartUp(): Boolean =
        appPathProvider.userHome
            .resolve(".config/autostart/$desktopFile")
            .toFile()
            .exists()

    override fun makeAutoStartUp() {
        runCatching {
            if (!isAutoStartUp()) {
                logger.info { "Make auto startup" }
                val desktopFilePath = appPathProvider.userHome.resolve(".config/autostart/$desktopFile")
                filePersist
                    .createOneFilePersist(desktopFilePath)
                    .saveBytes(
                        """
                        [Desktop Entry]
                        Type=Application
                        Name=CrossPaste
                        Exec=$appExePath --minimize
                        Categories=Utility
                        Terminal=false
                        X-GNOME-Autostart-enabled=true
                        X-GNOME-Autostart-Delay=10
                        X-MATE-Autostart-Delay=10
                        X-KDE-autostart-after=panel
                        """.trimIndent().encodeToByteArray(),
                    )
            }
        }.onFailure { e ->
            logger.error(e) { "Failed to make auto startup" }
        }
    }

    override fun removeAutoStartUp() {
        runCatching {
            if (isAutoStartUp()) {
                logger.info { "Remove auto startup" }
                appPathProvider.userHome
                    .resolve(".config/autostart/$desktopFile")
                    .toFile()
                    .delete()
            }
        }.onFailure { e ->
            logger.error(e) { "Failed to remove auto startup" }
        }
    }
}
