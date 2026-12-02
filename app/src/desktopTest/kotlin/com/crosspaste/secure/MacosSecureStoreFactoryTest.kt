package com.crosspaste.secure

import com.crosspaste.app.AppFileType
import com.crosspaste.app.AppInfo
import com.crosspaste.db.secure.MemorySecureIO
import com.crosspaste.path.AppPathProvider
import com.crosspaste.platform.macos.MacosKeychainHelper
import com.crosspaste.utils.EncryptUtils
import com.crosspaste.utils.getAppEnvUtils
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class MacosSecureStoreFactoryTest {

    @TempDir
    lateinit var tempDir: File

    private val appInfo = AppInfo("keychain-factory-test", "1.0.0", "test", "isolated-account")
    private val service = "crosspaste-${getAppEnvUtils().getCurrentAppEnv().name}-${appInfo.appInstanceId}"
    private val serializer = SecureKeyPairSerializer()
    private val secureFile: File
        get() = tempDir.resolve("secure.data")

    @BeforeTest
    fun setup() {
        mockkObject(MacosKeychainHelper)
        every { MacosKeychainHelper.getPassword(any(), any()) } returns null
        every { MacosKeychainHelper.addPassword(any(), any(), any()) } returns false
        every { MacosKeychainHelper.updatePassword(any(), any(), any()) } returns false
        every { MacosKeychainHelper.deletePassword(any(), any()) } returns false
    }

    @AfterTest
    fun cleanup() {
        unmockkObject(MacosKeychainHelper)
    }

    @Test
    fun `unreadable Keychain password preserves existing secure data`() {
        val original = byteArrayOf(1, 2, 3)
        secureFile.writeBytes(original)

        assertFailsWith<IllegalStateException> { createFactory().createSecureStore() }

        assertContentEquals(original, secureFile.readBytes())
        verify(exactly = 1) { MacosKeychainHelper.getPassword(service, appInfo.userName) }
        confirmVerified(MacosKeychainHelper)
    }

    @Test
    fun `undecipherable secure data preserves the file and the existing password`() {
        val original = byteArrayOf(1, 2, 3)
        secureFile.writeBytes(original)
        val password = EncryptUtils.secretKeyToString(EncryptUtils.generateAESKey())
        every { MacosKeychainHelper.getPassword(service, appInfo.userName) } returns password

        assertFails { createFactory().createSecureStore() }

        assertContentEquals(original, secureFile.readBytes())
        verify(exactly = 1) { MacosKeychainHelper.getPassword(service, appInfo.userName) }
        confirmVerified(MacosKeychainHelper)
    }

    @Test
    fun `refused Keychain insert does not persist a new identity`() {
        assertFailsWith<IllegalStateException> { createFactory().createSecureStore() }

        assertFalse(secureFile.exists())
        verify(exactly = 1) { MacosKeychainHelper.getPassword(service, appInfo.userName) }
        verify(exactly = 1) { MacosKeychainHelper.addPassword(service, appInfo.userName, any()) }
        confirmVerified(MacosKeychainHelper)
    }

    @Test
    fun `interrupted provisioning reuses the existing Keychain password`() =
        runBlocking {
            val key = EncryptUtils.generateAESKey()
            val password = EncryptUtils.secretKeyToString(key)
            every { MacosKeychainHelper.getPassword(service, appInfo.userName) } returns password

            val created = createFactory().createSecureStore()

            assertContentEquals(
                serializer.encodeSecureKeyPair(created.secureKeyPair),
                EncryptUtils.decryptData(key, secureFile.readBytes()),
            )
            verify(exactly = 1) { MacosKeychainHelper.getPassword(service, appInfo.userName) }
            confirmVerified(MacosKeychainHelper)
        }

    @Test
    fun `successful Keychain insert lets a new identity reopen unchanged`() =
        runBlocking {
            val password = slot<String>()
            every { MacosKeychainHelper.addPassword(service, appInfo.userName, capture(password)) } answers {
                assertFalse(secureFile.exists())
                true
            }

            val created = createFactory().createSecureStore()
            val encrypted = secureFile.readBytes()
            every { MacosKeychainHelper.getPassword(service, appInfo.userName) } returns password.captured

            val reopened = createFactory().createSecureStore()

            assertContentEquals(encrypted, secureFile.readBytes())
            assertContentEquals(
                serializer.encodeSecureKeyPair(created.secureKeyPair),
                serializer.encodeSecureKeyPair(reopened.secureKeyPair),
            )
            verify(exactly = 2) { MacosKeychainHelper.getPassword(service, appInfo.userName) }
            verify(exactly = 1) { MacosKeychainHelper.addPassword(service, appInfo.userName, any()) }
            confirmVerified(MacosKeychainHelper)
        }

    private fun createFactory(): MacosSecureStoreFactory {
        val paths = mockk<AppPathProvider>()
        every { paths.resolve("secure.data", AppFileType.ENCRYPT) } returns secureFile.toOkioPath()
        return MacosSecureStoreFactory(appInfo, paths, serializer, MemorySecureIO())
    }
}
