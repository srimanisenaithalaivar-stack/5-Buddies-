package com.example.di

import android.content.Context
import com.example.R
import com.example.calls.WebRtcCallEngine
import com.example.data.local.BuddiesDatabase
import com.example.data.local.LocalStorageManager
import com.example.data.local.PreferencesStore
import com.example.data.remote.AuthRepository
import com.example.data.remote.CallRepository
import com.example.data.remote.ChatRepository
import com.example.data.remote.GroupAndAdminRepository
import com.example.data.remote.MediaTransferRepository
import com.example.media.VoiceRecorderManager
import com.example.security.E2eeCryptoManager
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.storage

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val databaseId: String = appContext.getString(R.string.firestore_database_id)
    val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(databaseId)
    val auth: FirebaseAuth = Firebase.auth
    val storage: FirebaseStorage = Firebase.storage

    val roomDb: BuddiesDatabase = BuddiesDatabase.getInstance(appContext)
    val preferencesStore: PreferencesStore = PreferencesStore(appContext)
    val cryptoManager: E2eeCryptoManager = E2eeCryptoManager(appContext)
    val localStorageManager: LocalStorageManager = LocalStorageManager(
        appContext,
        roomDb.localMediaDao()
    )

    val authRepository: AuthRepository = AuthRepository(
        db = firestore,
        auth = auth,
        cryptoManager = cryptoManager,
        preferencesStore = preferencesStore
    )

    val groupAndAdminRepository: GroupAndAdminRepository = GroupAndAdminRepository(
        db = firestore,
        auth = auth,
        cryptoManager = cryptoManager,
        preferencesStore = preferencesStore
    )

    val chatRepository: ChatRepository = ChatRepository(
        db = firestore,
        auth = auth,
        storage = storage,
        cryptoManager = cryptoManager,
        pendingDao = roomDb.pendingMessageDao(),
        hiddenDao = roomDb.hiddenMessageDao(),
        localMediaDao = roomDb.localMediaDao(),
        localStorageManager = localStorageManager,
        preferencesStore = preferencesStore
    )

    val mediaTransferRepository: MediaTransferRepository = MediaTransferRepository(
        appContext = appContext,
        db = firestore,
        auth = auth,
        storage = storage,
        cryptoManager = cryptoManager,
        localMediaDao = roomDb.localMediaDao(),
        localStorageManager = localStorageManager,
        adminRepository = groupAndAdminRepository
    )

    val callRepository: CallRepository = CallRepository(
        db = firestore,
        auth = auth
    )

    val voiceRecorderManager: VoiceRecorderManager = VoiceRecorderManager(appContext)
    val webRtcCallEngine: WebRtcCallEngine = WebRtcCallEngine(appContext)
}

object AppContainerProvider {
    @Volatile
    private var instance: AppContainer? = null

    fun get(context: Context): AppContainer {
        return instance ?: synchronized(this) {
            instance ?: AppContainer(context.applicationContext).also { instance = it }
        }
    }
}
