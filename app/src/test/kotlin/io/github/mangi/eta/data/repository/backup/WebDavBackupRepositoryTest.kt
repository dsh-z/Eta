package io.github.mangi.eta.data.repository.backup

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class WebDavBackupRepositoryTest {

    @Test
    fun encryptsAndDecryptsBackupAcrossRoundTrip() {
        val plain = "Eta backup 中文".toByteArray()
        val encrypted = encryptBackupBytes(plain, "correct horse")
        assertTrue(isEncryptedBackup(encrypted))
        assertFalse(encrypted.contentEquals(plain))
        assertArrayEquals(plain, decryptBackupBytes(encrypted, "correct horse"))
    }

    @Test
    fun wrongPassphraseThrowsChineseDecryptError() {
        val encrypted = encryptBackupBytes("backup".toByteArray(), "正确口令")
        try {
            decryptBackupBytes(encrypted, "错误口令")
            throw AssertionError("错误口令不应解密成功")
        } catch (throwable: WebDavException) {
            assertEquals("备份解密失败：加密口令不正确或文件已损坏", throwable.message)
        }
    }

    @Test
    fun shaAndAutoBackupIntervalAreDeterministic() {
        val data = "same backup".toByteArray()
        val sha256 = sha256Hex(data)
        assertEquals("3c21896a10ff0a901ff9b9fb7256796d085ff6429e85a0fbf9c5e5d4a92b5081", sha256)
        val daily = WebDavBackupConfig(autoBackupIntervalHours = 24, lastBackupEpochMs = 1_000L)
        assertFalse(shouldRunAutoBackup(daily, 1_000L + 23 * 60 * 60 * 1000L))
        assertTrue(shouldRunAutoBackup(daily, 1_000L + 24 * 60 * 60 * 1000L))
        assertFalse(shouldRunAutoBackup(WebDavBackupConfig(), Long.MAX_VALUE))
    }

    @Test
    fun uploadResultCarriesUpdatedSummaryAndDedupUsesSavedDigest() {
        val original = WebDavBackupConfig(lastBackupEpochMs = 1_000L, lastBackupSha256 = "old")
        val digest = sha256Hex("new backup".toByteArray())
        val updated = configAfterBackup(original, digest, 2_000L)
        val summary = EtaBackupSummary(1, 2, 3, 4, 5)
        val result = WebDavUploadResult("backup.json", summary, updated)

        assertEquals(summary, result.summary)
        assertEquals(digest, result.updatedConfig.lastBackupSha256)
        assertEquals(2_000L, result.updatedConfig.lastBackupEpochMs)
        assertTrue(isSameBackup(result.updatedConfig, digest))
        assertFalse(isSameBackup(result.updatedConfig, "different"))
    }

    @Test
    fun normalizesServerUrlsAndRemoteDirectoriesSafely() {
        assertEquals(
            "https://dav.jianguoyun.com/dav/",
            WebDavBackupRepository.normalizeBaseUrl("dav.jianguoyun.com/dav"),
        )
        assertEquals(
            "https://dav.jianguoyun.com/dav/EtaBackup/My%20Phone/",
            WebDavBackupRepository.resolveDirectoryUrl(
                WebDavBackupConfig(
                    serverUrl = "https://dav.jianguoyun.com/dav/",
                    remotePath = "/EtaBackup/../My Phone/",
                ),
            ),
        )
    }

    @Test
    fun parsesPropfindXmlForJsonBackupsOnlyAndSortsDescending() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/dav/EtaBackup/</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype><D:collection/></D:resourcetype>
                  </D:prop>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/EtaBackup/readme.txt</D:href>
                <D:propstat>
                  <D:prop>
                    <D:displayname>readme.txt</D:displayname>
                    <D:getcontentlength>12</D:getcontentlength>
                  </D:prop>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/EtaBackup/Eta-iOS-backup-20261210-100000.eta-backup.json</D:href>
                <D:propstat>
                  <D:prop>
                    <D:getcontentlength>2048</D:getcontentlength>
                    <D:getlastmodified>Thu, 10 Dec 2026 02:00:00 GMT</D:getlastmodified>
                  </D:prop>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/EtaBackup/Eta-iOS-backup-20261210-183000.eta-backup.json</D:href>
                <D:propstat>
                  <D:prop>
                    <D:displayname>Eta-iOS-backup-20261210-183000.eta-backup.json</D:displayname>
                    <D:getcontentlength>4096</D:getcontentlength>
                    <D:getlastmodified>Thu, 10 Dec 2026 10:30:00 GMT</D:getlastmodified>
                  </D:prop>
                </D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        val backups = WebDavBackupRepository.parsePropfindBackups(
            xml = xml,
            directoryUrl = "https://dav.example.com/dav/EtaBackup/",
        )
        assertEquals(2, backups.size)
        assertEquals("Eta-iOS-backup-20261210-183000.eta-backup.json", backups[0].fileName)
        assertEquals("https://dav.example.com/dav/EtaBackup/Eta-iOS-backup-20261210-183000.eta-backup.json", backups[0].downloadUrl)
        assertEquals(4096L, backups[0].sizeBytes)
        assertEquals("Eta-iOS-backup-20261210-100000.eta-backup.json", backups[1].fileName)
    }

    @Test
    fun configPersistsAndReloadsRoundTrip() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val expected = WebDavBackupConfig(
            serverUrl = "https://dav.jianguoyun.com/dav/",
            remotePath = "EtaBackup",
            username = "tester@example.com",
            password = "app-secret-password",
        )
        WebDavBackupRepository.saveConfig(context, expected)
        val loaded = WebDavBackupRepository.loadConfig(context)
        assertEquals(expected, loaded)
        assertTrue(loaded.isConfigured)
    }
}
