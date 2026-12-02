package com.crosspaste.secure

import com.crosspaste.app.AppFileType
import com.crosspaste.app.AppInfo
import com.crosspaste.db.secure.SecureIO
import com.crosspaste.path.AppPathProvider
import com.crosspaste.platform.macos.MacosKeychainHelper
import com.crosspaste.presist.FilePersist
import com.crosspaste.utils.CryptographyUtils
import com.crosspaste.utils.EncryptUtils
import com.crosspaste.utils.getAppEnvUtils
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

class MacosSecureStoreFactory(
    private val appInfo: AppInfo,
    appPathProvider: AppPathProvider,
    private val secureKeyPairSerializer: SecureKeyPairSerializer,
    private val secureIO: SecureIO,
) : SecureStoreFactory {

    private val logger = KotlinLogging.logger {}

    private val appEnvUtils = getAppEnvUtils()

    private val filePersist =
        FilePersist.createOneFilePersist(
            appPathProvider.resolve("secure.data", AppFileType.ENCRYPT),
        )

    override fun createSecureStore(): SecureStore =
        runBlocking {
            val service = "crosspaste-${appEnvUtils.getCurrentAppEnv().name}-${appInfo.appInstanceId}"
            val file = filePersist.path.toFile()
            val password = MacosKeychainHelper.getPassword(service, appInfo.userName)

            if (!Files.notExists(file.toPath(), NOFOLLOW_LINKS)) {
                // A denied Keychain read must leave the existing identity intact.
                checkNotNull(password) {
                    "Cannot read the existing CrossPaste key. Unlock the login Keychain, allow CrossPaste access, and reopen the app."
                }
                val secretKey = EncryptUtils.stringToSecretKey(password)
                val data = EncryptUtils.decryptData(secretKey, file.readBytes())
                val secureKeyPair = secureKeyPairSerializer.decodeSecureKeyPair(data)
                return@runBlocking GeneralSecureStore(secureKeyPair, secureKeyPairSerializer, secureIO)
            }

            logger.info { "Generate secureKeyPair" }
            val secureKeyPair = CryptographyUtils.generateSecureKeyPair()
            val data = secureKeyPairSerializer.encodeSecureKeyPair(secureKeyPair)

            val secretKey =
                password?.let(EncryptUtils::stringToSecretKey) ?: EncryptUtils.generateAESKey().also { newKey ->
                    val added =
                        MacosKeychainHelper.addPassword(
                            service,
                            appInfo.userName,
                            EncryptUtils.secretKeyToString(newKey),
                        )
                    check(added) { "Cannot add the CrossPaste key to the login Keychain." }
                }
            val encryptData = EncryptUtils.encryptData(secretKey, data)
            filePersist.saveBytes(encryptData)
            GeneralSecureStore(secureKeyPair, secureKeyPairSerializer, secureIO)
        }
}
