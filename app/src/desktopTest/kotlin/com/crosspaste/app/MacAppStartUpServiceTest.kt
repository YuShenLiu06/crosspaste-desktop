package com.crosspaste.app

import com.crosspaste.config.DesktopConfigManager
import com.crosspaste.path.AppPathProvider
import com.crosspaste.presist.OneFilePersist
import com.crosspaste.utils.DesktopLocaleUtils
import io.mockk.every
import io.mockk.mockk
import okio.Path.Companion.toOkioPath
import org.w3c.dom.Node
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MacAppStartUpServiceTest {

    @Test
    fun `Apple Silicon creates a valid launch agent with allocator environment`() =
        withFixture(appName = "CrossPaste & Test.app") { fixture ->
            assertFalse(fixture.service.isAutoStartUp())
            fixture.service.followConfig()
            assertTrue(fixture.service.isAutoStartUp())
            assertAllocatorEnvironment(fixture)
        }

    @Test
    fun `Apple Silicon migrates the exact old launch agent`() =
        withFixture { fixture ->
            Files.writeString(fixture.plist, legacyPlist(fixture.executable))
            fixture.service.followConfig()
            assertAllocatorEnvironment(fixture)
        }

    @Test
    fun `already migrated launch agent is not rewritten`() =
        withFixture { fixture ->
            fixture.service.followConfig()
            assertAllocatorEnvironment(fixture)
            assertUnchanged(fixture)
        }

    @Test
    fun `custom launch agent is not overwritten`() =
        withFixture { fixture ->
            val custom =
                legacyPlist(fixture.executable).replace(
                    "    <key>RunAtLoad</key>",
                    """
                        |    <key>EnvironmentVariables</key>
                        |    <dict>
                        |        <key>MallocSpaceEfficient</key>
                        |        <string>0</string>
                        |    </dict>
                        |    <key>RunAtLoad</key>
                    """.trimMargin(),
                )
            Files.writeString(fixture.plist, custom)
            assertUnchanged(fixture)

            val oldInstall = legacyPlist("/Applications/Other CrossPaste.app/Contents/MacOS/CrossPaste")
            Files.writeString(fixture.plist, oldInstall)
            assertUnchanged(fixture)
        }

    @Test
    fun `Intel creates and keeps the legacy launch agent`() =
        withFixture(architecture = "x86_64") { fixture ->
            fixture.service.followConfig()
            assertEquals(legacyPlist(fixture.executable), Files.readString(fixture.plist))
            assertUnchanged(fixture)
        }

    @Test
    fun `disabled auto startup does not create a launch agent`() =
        withFixture { fixture ->
            fixture.config.updateConfig("enableAutoStartUp", false)
            fixture.service.followConfig()
            assertFalse(Files.exists(fixture.plist))
        }

    @Test
    fun `migration does not replace a symbolic link to a legacy plist`() =
        withFixture { fixture ->
            if (!Files.getFileStore(fixture.plist.parent).supportsFileAttributeView("posix")) return@withFixture
            val original = legacyPlist(fixture.executable)
            val target = fixture.plist.resolveSibling("managed-elsewhere.plist")
            Files.writeString(target, original)
            Files.createSymbolicLink(fixture.plist, target)
            fixture.service.followConfig()
            assertTrue(Files.isSymbolicLink(fixture.plist))
            assertEquals(original, Files.readString(target))
        }

    private fun assertAllocatorEnvironment(fixture: Fixture) {
        val document =
            DocumentBuilderFactory
                .newInstance()
                .apply {
                    setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
                }.newDocumentBuilder()
                .parse(fixture.plist.toFile())
        val keys = document.getElementsByTagName("key")
        val values =
            (0 until keys.length).associate { index ->
                val key = keys.item(index)
                val value =
                    generateSequence(key.nextSibling) { it.nextSibling }
                        .first { it.nodeType == Node.ELEMENT_NODE }
                key.textContent to value
            }
        assertEquals("dict", values.getValue("EnvironmentVariables").nodeName)
        assertEquals("string", values.getValue("MallocSpaceEfficient").nodeName)
        assertEquals("1", values.getValue("MallocSpaceEfficient").textContent)
        assertEquals("true", values.getValue("RunAtLoad").nodeName)
        val arguments = values.getValue("ProgramArguments")
        val strings =
            (0 until arguments.childNodes.length)
                .map { arguments.childNodes.item(it) }
                .filter { it.nodeName == "string" }
                .map { it.textContent }
        assertEquals(listOf(fixture.executable, "--minimize"), strings)
    }

    private fun assertUnchanged(fixture: Fixture) {
        val content = Files.readString(fixture.plist)
        Files.setLastModifiedTime(fixture.plist, FileTime.fromMillis(1_000_000))
        val before = Files.getLastModifiedTime(fixture.plist)
        fixture.service.followConfig()
        assertEquals(content, Files.readString(fixture.plist))
        assertEquals(before, Files.getLastModifiedTime(fixture.plist))
    }

    private fun legacyPlist(executable: String): String =
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
        <plist version="1.0">
        <dict>
            <key>Label</key>
            <string>$bundleId</string>
            <key>ProgramArguments</key>
            <array>
                <string>$executable</string>
                <string>--minimize</string>
            </array>
            <key>RunAtLoad</key>
            <true/>
        </dict>
        </plist>
        """.trimIndent()

    private fun withFixture(
        architecture: String = "aarch64",
        appName: String = "CrossPaste.app",
        test: (Fixture) -> Unit,
    ) {
        val scratch = Files.createTempDirectory("crosspaste-launch-agent")
        try {
            val home = scratch.toOkioPath()
            val app = home.resolve(appName)
            val config = DesktopConfigManager(OneFilePersist(home.resolve("appConfig.json")), DesktopLocaleUtils)
            val provider =
                mockk<AppPathProvider> {
                    every { userHome } returns home
                    every { pasteAppPath } returns app
                }
            val plist = Files.createDirectories(scratch.resolve("Library/LaunchAgents")).resolve("$bundleId.plist")
            val service = MacAppStartUpService(config, provider, architecture, bundleId)
            test(Fixture(plist, app.resolve("Contents/MacOS/CrossPaste").toString(), config, service))
        } finally {
            scratch.toFile().deleteRecursively()
        }
    }

    private data class Fixture(
        val plist: Path,
        val executable: String,
        val config: DesktopConfigManager,
        val service: MacAppStartUpService,
    )

    companion object {
        private const val bundleId = "com.crosspaste.test.autostart"
    }
}
