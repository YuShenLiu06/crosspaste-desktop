package com.crosspaste.macos

import com.crosspaste.platform.macos.MacosKeychainHelper
import com.crosspaste.utils.getPlatformUtils
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MacosKeychainHelperTest {

    @Test
    fun `adding an existing keychain record preserves its password`() {
        val platform = getPlatformUtils().platform
        assumeTrue(platform.isMacos(), "Test requires macOS")

        val service = "com.crosspaste.test.${UUID.randomUUID()}"
        val account = "test"
        assertTrue(MacosKeychainHelper.addPassword(service, account, "original"))
        try {
            assertFalse(MacosKeychainHelper.addPassword(service, account, "replacement"))
            assertEquals("original", MacosKeychainHelper.getPassword(service, account))
            assertTrue(MacosKeychainHelper.updatePassword(service, account, "updated"))
            assertEquals("updated", MacosKeychainHelper.getPassword(service, account))
            assertTrue(MacosKeychainHelper.deletePassword(service, account))
            assertNull(MacosKeychainHelper.getPassword(service, account))
        } finally {
            MacosKeychainHelper.deletePassword(service, account)
        }
    }
}
