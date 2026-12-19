package com.example

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.LocalMediaDao
import com.example.data.local.LocalMediaEntity
import com.example.data.local.LocalStorageManager
import com.example.data.remote.AuthRepository
import com.example.data.remote.MediaTransferRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BuddiesAuthAndMediaTest {

    private lateinit var context: Context
    private lateinit var storageManager: LocalStorageManager

    private val fakeDao = object : LocalMediaDao {
        override fun observeAll(): Flow<List<LocalMediaEntity>> = flowOf(emptyList())
        override suspend fun getByAttachmentId(attachmentId: String): LocalMediaEntity? = null
        override suspend fun getByMessageId(messageId: String): LocalMediaEntity? = null
        override suspend fun upsert(entity: LocalMediaEntity) = Unit
        override suspend fun deleteById(attachmentId: String) = Unit
        override suspend fun deleteByCategory(category: String) = Unit
        override suspend fun clearAll() = Unit
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        // Provide realistic available disk space (1024 MB) for Robolectric's StatFs shadow
        ShadowStatFs.registerStats(context.filesDir.absolutePath, 262_144, 262_144, 262_144)
        storageManager = LocalStorageManager(context, fakeDao)
    }

    @Test
    fun `e164 normalization handles valid and invalid phone numbers`() {
        assertEquals("+919999900001", AuthRepository.validateAndNormalizeE164("+91", "9999900001").getOrThrow())
        assertEquals("+919999900001", AuthRepository.validateAndNormalizeE164("+91", "09999900001").getOrThrow())
        assertEquals("+919999900001", AuthRepository.validateAndNormalizeE164("+91", "99999 00001").getOrThrow())
        assertEquals("+14155550199", AuthRepository.validateAndNormalizeE164("+91", "+1 (415) 555-0199").getOrThrow())

        assertTrue(AuthRepository.validateAndNormalizeE164("+91", "12345").isFailure)
        assertTrue(AuthRepository.validateAndNormalizeE164("+91", "999990000112").isFailure)
        assertTrue(AuthRepository.validateAndNormalizeE164("", "9999900001").isFailure)
        assertTrue(AuthRepository.validateAndNormalizeE164("+91", "+0123456").isFailure)
    }

    @Test
    fun `phone auth errors map to distinct understandable messages`() {
        val disabled = AuthRepository.mapPhoneAuthError(IllegalStateException("OPERATION_NOT_ALLOWED"))
        assertTrue(disabled.contains("disabled in Firebase Console", ignoreCase = true))

        val quota = AuthRepository.mapPhoneAuthError(IllegalStateException("TOO_MANY_ATTEMPTS_TRY_LATER"))
        assertTrue(quota.contains("quota exceeded", ignoreCase = true))

        val captcha = AuthRepository.mapPhoneAuthError(IllegalStateException("CAPTCHA_CHECK_FAILED"))
        assertTrue(captcha.contains("App verification failed", ignoreCase = true))

        val invalidPhone = AuthRepository.mapPhoneAuthError(IllegalStateException("INVALID_PHONE_NUMBER"))
        assertTrue(invalidPhone.contains("Invalid phone number", ignoreCase = true))

        val network = AuthRepository.mapPhoneAuthError(IllegalStateException("network timeout"))
        assertTrue(network.contains("Network error", ignoreCase = true))

        val sms = AuthRepository.mapPhoneAuthError(IllegalStateException("SMS_UNAVAILABLE"))
        assertTrue(sms.contains("SMS delivery failed", ignoreCase = true))
    }

    @Test
    fun `otp verify errors map to distinct messages`() {
        val expired = AuthRepository.mapOtpVerifyError(IllegalStateException("ERROR_SESSION_EXPIRED"))
        assertTrue(expired.contains("expired", ignoreCase = true))

        val wrong = AuthRepository.mapOtpVerifyError(IllegalStateException("INVALID_VERIFICATION_CODE"))
        assertTrue(wrong.contains("Incorrect OTP", ignoreCase = true))

        val quota = AuthRepository.mapOtpVerifyError(IllegalStateException("TOO_MANY_ATTEMPTS"))
        assertTrue(quota.contains("Too many incorrect attempts", ignoreCase = true))

        val network = AuthRepository.mapOtpVerifyError(IllegalStateException("network error"))
        assertTrue(network.contains("Network error", ignoreCase = true))

        val disabled = AuthRepository.mapOtpVerifyError(IllegalStateException("USER_DISABLED"))
        assertTrue(disabled.contains("disabled", ignoreCase = true))
    }

    @Test
    fun `mime type fallback covers images videos audio docs archives`() {
        assertEquals("image/jpeg", LocalStorageManager.inferMimeTypeFromFileName("photo.jpg"))
        assertEquals("image/jpeg", LocalStorageManager.inferMimeTypeFromFileName("photo.JPEG"))
        assertEquals("image/png", LocalStorageManager.inferMimeTypeFromFileName("pic.png"))
        assertEquals("image/webp", LocalStorageManager.inferMimeTypeFromFileName("pic.webp"))
        assertEquals("image/gif", LocalStorageManager.inferMimeTypeFromFileName("anim.gif"))
        assertEquals("video/mp4", LocalStorageManager.inferMimeTypeFromFileName("clip.mp4"))
        assertEquals("audio/mpeg", LocalStorageManager.inferMimeTypeFromFileName("song.mp3"))
        assertEquals("audio/mp4", LocalStorageManager.inferMimeTypeFromFileName("note.m4a"))
        assertEquals("audio/ogg", LocalStorageManager.inferMimeTypeFromFileName("voice.opus"))
        assertEquals("application/pdf", LocalStorageManager.inferMimeTypeFromFileName("report.pdf"))
        assertEquals("application/msword", LocalStorageManager.inferMimeTypeFromFileName("doc.doc"))
        assertEquals(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            LocalStorageManager.inferMimeTypeFromFileName("doc.docx")
        )
        assertEquals("application/vnd.ms-excel", LocalStorageManager.inferMimeTypeFromFileName("sheet.xls"))
        assertEquals(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            LocalStorageManager.inferMimeTypeFromFileName("sheet.xlsx")
        )
        assertEquals("application/vnd.ms-powerpoint", LocalStorageManager.inferMimeTypeFromFileName("deck.ppt"))
        assertEquals(
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            LocalStorageManager.inferMimeTypeFromFileName("deck.pptx")
        )
        assertEquals("text/plain", LocalStorageManager.inferMimeTypeFromFileName("notes.txt"))
        assertEquals("application/zip", LocalStorageManager.inferMimeTypeFromFileName("archive.zip"))
    }

    @Test
    fun `stageAndInspectUriStreaming stages once computes sha256 and exports copy`() {
        runBlocking {
        val payload = "Buddies private attachment test payload 1234567890".toByteArray()
        val expectedSha = MessageDigest.getInstance("SHA-256").digest(payload)
            .joinToString("") { "%02x".format(it) }

        val sourceFile = File(context.cacheDir, "sample_report.pdf").apply { writeBytes(payload) }
        val (inspected, staged) = storageManager.stageAndInspectUriStreaming(
            uri = Uri.fromFile(sourceFile),
            maxAllowedBytes = 2L * 1024L * 1024L,
            stagingFileProvider = { name -> storageManager.createStagingFile("att_test_1", name) }
        )

        try {
            assertEquals("sample_report.pdf", inspected.fileName)
            assertEquals("application/pdf", inspected.mimeType)
            assertEquals(payload.size.toLong(), inspected.sizeBytes)
            assertEquals(expectedSha, inspected.sha256)
            assertTrue(staged.exists())
            assertEquals(payload.size.toLong(), staged.length())

            val exportedFile = File(context.cacheDir, "exported_copy.pdf")
            val exportResult = storageManager.exportFileToUri(staged, Uri.fromFile(exportedFile))
            assertTrue(exportResult.isSuccess)
            assertTrue(exportedFile.exists())
            assertEquals(payload.toList(), exportedFile.readBytes().toList())
            exportedFile.delete()
        } finally {
            storageManager.safeDeleteStagingFile(staged)
            sourceFile.delete()
        }
        }
    }

    @Test
    fun `stageAndInspectUriStreaming cleans staging file when size limit exceeded`() = runBlocking {
        val oversizePayload = ByteArray(1_100_000) { 0x42 }
        val sourceFile = File(context.cacheDir, "big_video.mp4").apply { writeBytes(oversizePayload) }
        val targetStaging = storageManager.createStagingFile("att_big_1", "big_video.mp4")

        val threw = try {
            storageManager.stageAndInspectUriStreaming(
                uri = Uri.fromFile(sourceFile),
                maxAllowedBytes = 1_048_576L,
                stagingFileProvider = { targetStaging }
            )
            false
        } catch (e: IllegalArgumentException) {
            e.message?.contains("exceeds the group limit") == true
        } finally {
            sourceFile.delete()
        }

        assertTrue("Expected group limit failure", threw)
        assertFalse("Expected partial staging file to be deleted", targetStaging.exists())
    }

    @Test
    fun `stageAndInspectUriStreaming rejects unsupported URI scheme`() = runBlocking {
        val threw = try {
            storageManager.stageAndInspectUriStreaming(
                uri = Uri.parse("https://example.com/file.pdf"),
                maxAllowedBytes = 10L * 1024L * 1024L,
                stagingFileProvider = { storageManager.createStagingFile("att_bad", it) }
            )
            false
        } catch (e: IllegalArgumentException) {
            e.message?.contains("Unsupported file location scheme") == true
        }
        assertTrue(threw)
    }

    @Test
    fun `storage error mapping differentiates missing bucket object permission and network`() {
        val uploadMissing = MediaTransferRepository.mapStorageError(
            IllegalStateException("Object does not exist at location."),
            isUpload = true
        )
        assertTrue(uploadMissing.contains("Storage is enabled", ignoreCase = true))

        val downloadMissing = MediaTransferRepository.mapStorageError(
            IllegalStateException("Object does not exist at location."),
            isUpload = false
        )
        assertTrue(downloadMissing.contains("no longer exists", ignoreCase = true))

        val bucket404 = MediaTransferRepository.mapStorageError(
            IllegalStateException("HTTP 404 Not Found."),
            isUpload = true
        )
        assertTrue(bucket404.contains("bucket was not found", ignoreCase = true))

        val denied = MediaTransferRepository.mapStorageError(
            IllegalStateException("User does not have permission"),
            isUpload = true
        )
        assertTrue(denied.contains("Access denied", ignoreCase = true))

        val net = MediaTransferRepository.mapStorageError(
            IllegalStateException("connection timeout"),
            isUpload = false
        )
        assertTrue(net.contains("Network connection interrupted", ignoreCase = true))
    }
}
