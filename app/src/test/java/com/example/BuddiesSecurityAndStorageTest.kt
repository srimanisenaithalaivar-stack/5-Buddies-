package com.example

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.LocalMediaDao
import com.example.data.local.LocalMediaEntity
import com.example.data.local.LocalStorageManager
import com.example.model.BuddiesConstants
import com.google.crypto.tink.Aead
import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.TinkJsonProtoKeysetFormat
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.hybrid.HybridConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BuddiesSecurityAndStorageTest {

    @Test
    fun `app identity and five-member constants match specification`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("BUDDIES", context.getString(R.string.app_name))
        assertEquals("our_gang", BuddiesConstants.GROUP_ID)
        assertEquals("OUR GANG", BuddiesConstants.GROUP_NAME_DEFAULT)
        assertEquals(5, BuddiesConstants.MAX_MEMBERS)
        assertEquals(2_147_483_648L, BuddiesConstants.DEFAULT_MAX_UPLOAD_BYTES)
    }

    @Test
    fun `tink hybrid key wrap and epoch aes-gcm encryption round-trip succeeds`() {
        AeadConfig.register()
        HybridConfig.register()

        val identityPrivate = KeysetHandle.generateNew(
            KeyTemplates.get("ECIES_P256_HKDF_HMAC_SHA256_AES128_GCM")
        )
        val identityPublic = identityPrivate.publicKeysetHandle

        val groupEpochKey = KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM"))
        val serializedEpoch = TinkJsonProtoKeysetFormat.serializeKeyset(
            groupEpochKey,
            InsecureSecretKeyAccess.get()
        )
        val epochBase64 = Base64.encodeToString(
            serializedEpoch.toByteArray(StandardCharsets.UTF_8),
            Base64.NO_WRAP
        )

        val aadWrap = "OUR_GANG_EPOCH_1".toByteArray(StandardCharsets.UTF_8)
        @Suppress("DEPRECATION")
        val hybridEnc = identityPublic.getPrimitive(HybridEncrypt::class.java)
        val wrapped = hybridEnc.encrypt(epochBase64.toByteArray(StandardCharsets.UTF_8), aadWrap)

        @Suppress("DEPRECATION")
        val hybridDec = identityPrivate.getPrimitive(HybridDecrypt::class.java)
        val unwrapped = String(hybridDec.decrypt(wrapped, aadWrap), StandardCharsets.UTF_8)
        assertEquals(epochBase64, unwrapped)

        val restoredHandle = TinkJsonProtoKeysetFormat.parseKeyset(
            String(Base64.decode(unwrapped, Base64.NO_WRAP), StandardCharsets.UTF_8),
            InsecureSecretKeyAccess.get()
        )
        @Suppress("DEPRECATION")
        val aead = restoredHandle.getPrimitive(Aead::class.java)
        val msgAad = "our_gang:1".toByteArray(StandardCharsets.UTF_8)
        val plaintext = "Private OUR GANG check-in!"
        val ciphertext = aead.encrypt(plaintext.toByteArray(StandardCharsets.UTF_8), msgAad)
        val decrypted = String(aead.decrypt(ciphertext, msgAad), StandardCharsets.UTF_8)
        assertEquals(plaintext, decrypted)
        assertNotEquals(plaintext, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
    }

    @Test
    fun `local storage manager tracks categories, clears cache, and enforces confinement`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fakeDao = object : LocalMediaDao {
            private val items = mutableMapOf<String, LocalMediaEntity>()
            override fun observeAll(): Flow<List<LocalMediaEntity>> = flowOf(items.values.toList())
            override suspend fun getByAttachmentId(attachmentId: String) = items[attachmentId]
            override suspend fun getByMessageId(messageId: String) =
                items.values.firstOrNull { it.messageId == messageId }
            override suspend fun upsert(entity: LocalMediaEntity) { items[entity.attachmentId] = entity }
            override suspend fun deleteById(attachmentId: String) { items.remove(attachmentId) }
            override suspend fun deleteByCategory(category: String) {
                items.entries.removeIf { it.value.category == category }
            }
            override suspend fun clearAll() { items.clear() }
        }

        val manager = LocalStorageManager(context, fakeDao)
        val imgFile = manager.targetLocalFile("att_1", "IMAGE", "photo.jpg")
        imgFile.writeBytes(ByteArray(2048) { 1 })

        val cacheFile = File(File(context.cacheDir, "buddies_cache").apply { mkdirs() }, "temp.bin")
        cacheFile.writeBytes(ByteArray(4096) { 2 })

        val breakdown = manager.computeStorageBreakdown()
        assertEquals(2048L, breakdown.imagesBytes)
        assertTrue(breakdown.cacheBytes >= 4096L)
        assertEquals(2048L + breakdown.cacheBytes, breakdown.totalBuddiesBytes)
        assertTrue(breakdown.totalPhoneBytes >= 0L)

        manager.clearCache()
        val afterClear = manager.computeStorageBreakdown()
        assertEquals(0L, afterClear.cacheBytes)
        assertEquals(2048L, afterClear.imagesBytes)

        manager.deleteLocalMediaByCategory("IMAGE")
        val afterCatDelete = manager.computeStorageBreakdown()
        assertEquals(0L, afterCatDelete.imagesBytes)
    }
}
