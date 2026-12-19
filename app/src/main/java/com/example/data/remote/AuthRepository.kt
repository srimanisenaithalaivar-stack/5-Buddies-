package com.example.data.remote

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.example.R
import com.example.data.local.PreferencesStore
import com.example.model.AuthorizedMember
import com.example.model.BuddiesConstants
import com.example.model.MemberSlot
import com.example.security.E2eeCryptoManager
import com.example.security.OperationType
import com.example.security.handleFirestoreError
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.firebase.FirebaseException
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthMissingActivityForRecaptchaException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

tailrec fun Context?.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

sealed interface MembershipStatus {
    data object Checking : MembershipStatus
    data class Authorized(
        val uid: String,
        val role: String,
        val slotNumber: Int,
        val sessionEpoch: Long,
        val needsProfileSetup: Boolean
    ) : MembershipStatus
    data class Suspended(val reason: String) : MembershipStatus
    data class Unauthorized(val reason: String) : MembershipStatus
    data class Error(val message: String) : MembershipStatus
}

sealed interface OtpVerificationEvent {
    data class CodeSent(
        val verificationId: String,
        val resendToken: PhoneAuthProvider.ForceResendingToken
    ) : OtpVerificationEvent
    data object AutoVerified : OtpVerificationEvent
    data class Failed(val message: String) : OtpVerificationEvent
}

class AuthRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth,
    private val cryptoManager: E2eeCryptoManager,
    private val preferencesStore: PreferencesStore
) {
    companion object {
        private const val TAG = "AuthRepository"
        private val E164_REGEX = Regex("^\\+[1-9][0-9]{7,14}$")

        /**
         * Validates and normalizes a phone number into strict E.164 format (+[country][number]).
         * Strips spaces/dashes/parentheses and optional leading trunk zero on national input.
         */
        fun validateAndNormalizeE164(countryCode: String, rawNumber: String): Result<String> {
            val trimmedInput = rawNumber.trim()
            val candidate = if (trimmedInput.startsWith("+")) {
                "+" + trimmedInput.drop(1).filter { it.isDigit() }
            } else {
                val ccDigits = countryCode.filter { it.isDigit() }
                if (ccDigits.isEmpty()) {
                    return Result.failure(IllegalArgumentException("Enter a valid country code (e.g., +91)."))
                }
                val nationalDigits = trimmedInput.filter { it.isDigit() }.trimStart('0')
                if (ccDigits == "91" && nationalDigits.length != 10) {
                    return Result.failure(IllegalArgumentException("Enter a valid 10-digit Indian mobile number."))
                }
                "+$ccDigits$nationalDigits"
            }

            return if (E164_REGEX.matches(candidate)) {
                Result.success(candidate)
            } else {
                Result.failure(
                    IllegalArgumentException("Enter a valid mobile number in international format (e.g., +919876543210).")
                )
            }
        }

        /**
         * Maps Firebase Phone Authentication exceptions to clear, distinct, user-friendly messages.
         */
        fun mapPhoneAuthError(error: Throwable): String {
            val code = (error as? FirebaseAuthException)?.errorCode?.uppercase().orEmpty()
            val msg = error.message.orEmpty()
            val combined = "$code $msg"

            return when {
                combined.contains("OPERATION_NOT_ALLOWED", ignoreCase = true) ||
                    combined.contains("provider is disabled", ignoreCase = true) ||
                    combined.contains("not enabled", ignoreCase = true) ->
                    "Phone OTP sign-in is disabled in Firebase Console. Enable the Phone provider under Authentication > Sign-in method."

                error is FirebaseTooManyRequestsException ||
                    combined.contains("TOO_MANY_ATTEMPTS", ignoreCase = true) ||
                    combined.contains("QUOTA_EXCEEDED", ignoreCase = true) ->
                    "SMS quota exceeded or too many OTP attempts. Please wait a few minutes before trying again."

                error is FirebaseAuthMissingActivityForRecaptchaException ||
                    combined.contains("CAPTCHA_CHECK_FAILED", ignoreCase = true) ||
                    combined.contains("APP_NOT_AUTHORIZED", ignoreCase = true) ||
                    combined.contains("MISSING_CLIENT_IDENTIFIER", ignoreCase = true) ||
                    combined.contains("PLAY_INTEGRITY", ignoreCase = true) ||
                    combined.contains("SAFETY_NET", ignoreCase = true) ->
                    "App verification failed for Phone Auth. Confirm Play Integrity/reCAPTCHA and your SHA-1 & SHA-256 fingerprints in Firebase Console."

                code == "ERROR_INVALID_PHONE_NUMBER" ||
                    combined.contains("INVALID_PHONE_NUMBER", ignoreCase = true) ||
                    (error is FirebaseAuthInvalidCredentialsException && !combined.contains("CODE", ignoreCase = true)) ->
                    "Invalid phone number format. Please include the country code (e.g., +919876543210)."

                error is FirebaseNetworkException ||
                    combined.contains("network", ignoreCase = true) ||
                    combined.contains("timeout", ignoreCase = true) ->
                    "Network error while contacting authentication servers. Check your internet connection and try again."

                combined.contains("SMS_UNAVAILABLE", ignoreCase = true) ||
                    combined.contains("DELIVERY", ignoreCase = true) ||
                    combined.contains("SMS", ignoreCase = true) ->
                    "SMS delivery failed. Check your mobile signal, SMS blocking settings, and Firebase SMS region policy."

                else -> error.localizedMessage?.takeIf { it.isNotBlank() } ?: "Phone verification failed. Please try again."
            }
        }

        /**
         * Maps OTP verification errors to distinct, actionable messages.
         */
        fun mapOtpVerifyError(error: Throwable): String {
            val code = (error as? FirebaseAuthException)?.errorCode?.uppercase().orEmpty()
            val msg = error.message.orEmpty()
            val combined = "$code $msg"

            return when {
                code == "ERROR_SESSION_EXPIRED" ||
                    combined.contains("SESSION_EXPIRED", ignoreCase = true) ||
                    combined.contains("expired", ignoreCase = true) ->
                    "This OTP has expired. Tap Resend OTP to receive a new verification code."

                code == "ERROR_INVALID_VERIFICATION_CODE" ||
                    combined.contains("INVALID_VERIFICATION_CODE", ignoreCase = true) ||
                    error is FirebaseAuthInvalidCredentialsException ->
                    "Incorrect OTP code. Please check the 6-digit code in your SMS and try again."

                error is FirebaseTooManyRequestsException ||
                    combined.contains("TOO_MANY_ATTEMPTS", ignoreCase = true) ->
                    "Too many incorrect attempts. Please wait a few minutes and request a new OTP."

                error is FirebaseNetworkException ||
                    combined.contains("network", ignoreCase = true) ||
                    combined.contains("timeout", ignoreCase = true) ->
                    "Network error while verifying OTP. Check your internet connection and try again."

                code == "ERROR_USER_DISABLED" ||
                    combined.contains("USER_DISABLED", ignoreCase = true) ->
                    "This account has been disabled. Contact the OUR GANG Owner."

                else -> error.localizedMessage?.takeIf { it.isNotBlank() } ?: "OTP verification failed. Please try again."
            }
        }
    }

    fun authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
        val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            trySend(firebaseAuth.currentUser)
        }
        auth.addAuthStateListener(listener)
        awaitClose { auth.removeAuthStateListener(listener) }
    }

    fun attemptAutoSignIn(
        context: Context,
        credentialManager: CredentialManager,
        onAuthSuccess: () -> Unit,
        onUnauthenticated: () -> Unit,
        scope: CoroutineScope
    ) {
        if (auth.currentUser != null) {
            onAuthSuccess()
            return
        }
        val activity = context.findActivity() ?: run {
            onUnauthenticated()
            return
        }
        val clientId = try {
            context.getString(R.string.default_web_client_id)
        } catch (_: Exception) {
            onUnauthenticated()
            return
        }
        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(true)
            .setServerClientId(clientId)
            .setAutoSelectEnabled(true)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()

        scope.launch {
            try {
                val cred = credentialManager.getCredential(activity, request).credential
                if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                    auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
                    onAuthSuccess()
                } else {
                    onUnauthenticated()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onUnauthenticated()
            }
        }
    }

    fun onGoogleSignInClicked(
        context: Context,
        credentialManager: CredentialManager,
        onAuthSuccess: () -> Unit,
        onAuthError: (String) -> Unit,
        scope: CoroutineScope,
        onAuthCancelled: () -> Unit = {}
    ) {
        val activity = context.findActivity() ?: run {
            onAuthError("Unable to launch Google Sign-In without an Activity context")
            return
        }
        val clientId = try {
            context.getString(R.string.default_web_client_id)
        } catch (_: Exception) {
            onAuthError("Google Sign-In configuration missing")
            return
        }
        val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(signInOption)
            .build()

        scope.launch {
            try {
                val cred = credentialManager.getCredential(activity, request).credential
                if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                    auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
                    onAuthSuccess()
                } else {
                    onAuthError("Unexpected credential type")
                }
            } catch (e: GetCredentialCancellationException) {
                Log.w(TAG, "Google Sign-In flow cancelled or dismissed: ${e.message}", e)
                onAuthCancelled()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Google Sign-In failed", e)
                onAuthError(e.localizedMessage ?: "Sign in failed")
            }
        }
    }

    fun sendPhoneOtp(
        activity: Activity,
        e164Phone: String,
        resendToken: PhoneAuthProvider.ForceResendingToken? = null,
        scope: CoroutineScope,
        onEvent: (OtpVerificationEvent) -> Unit
    ) {
        val callbacks = object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
            override fun onVerificationCompleted(credential: PhoneAuthCredential) {
                scope.launch {
                    try {
                        auth.signInWithCredential(credential).await()
                        onEvent(OtpVerificationEvent.AutoVerified)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        onEvent(OtpVerificationEvent.Failed(mapOtpVerifyError(e)))
                    }
                }
            }

            override fun onVerificationFailed(e: FirebaseException) {
                Log.w(TAG, "Phone verification failed [${(e as? FirebaseAuthException)?.errorCode}]: ${e.message}")
                onEvent(OtpVerificationEvent.Failed(mapPhoneAuthError(e)))
            }

            override fun onCodeSent(
                verificationId: String,
                token: PhoneAuthProvider.ForceResendingToken
            ) {
                onEvent(OtpVerificationEvent.CodeSent(verificationId, token))
            }
        }

        val builder = PhoneAuthOptions.newBuilder(auth)
            .setPhoneNumber(e164Phone)
            .setTimeout(60L, TimeUnit.SECONDS)
            .setActivity(activity)
            .setCallbacks(callbacks)
        if (resendToken != null) {
            builder.setForceResendingToken(resendToken)
        }
        try {
            PhoneAuthProvider.verifyPhoneNumber(builder.build())
        } catch (e: Exception) {
            Log.w(TAG, "PhoneAuthProvider.verifyPhoneNumber threw: ${e.message}")
            onEvent(OtpVerificationEvent.Failed(mapPhoneAuthError(e)))
        }
    }

    suspend fun verifyOtpCode(verificationId: String, smsCode: String): Result<Unit> = try {
        val credential = PhoneAuthProvider.getCredential(verificationId, smsCode.trim())
        auth.signInWithCredential(credential).await()
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "OTP code sign-in failed [${(e as? FirebaseAuthException)?.errorCode}]", e)
        Result.failure(IllegalStateException(mapOtpVerifyError(e), e))
    }

    /**
     * Verifies the authenticated Firebase user against server-enforced Firestore rules
     * without embedding the 5-member phone allowlist in client source code.
     */
    suspend fun verifyMembershipAndBootstrap(): MembershipStatus {
        val user = auth.currentUser ?: return MembershipStatus.Unauthorized("Not signed in")
        val uid = user.uid
        return try {
            cryptoManager.ensureInitialized()
            val pubKeyJson = cryptoManager.getPublicKeyJson()
            val fingerprint = cryptoManager.getPublicKeyFingerprint()

            // 1. Check existing authorizedMembers/{uid}
            val authDocRef = db.collection("authorizedMembers").document(uid)
            val existingAuth = try {
                authDocRef.get().await()
            } catch (e: FirebaseFirestoreException) {
                if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                    handleFirestoreError(e, OperationType.GET, authDocRef.path)
                    return MembershipStatus.Unauthorized("This account is not on the OUR GANG allowlist.")
                }
                throw e
            }

            if (existingAuth.exists()) {
                val member = existingAuth.toObject(AuthorizedMember::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    ?: return MembershipStatus.Unauthorized("Invalid membership record")
                if (member.status != "active") {
                    return MembershipStatus.Suspended("Your BUDDIES account has been suspended by the Owner.")
                }
                val prefs = preferencesStore.preferences.first()
                if (member.sessionEpoch > prefs.sessionEpoch && prefs.sessionEpoch > 0L && member.publicKeyJson == pubKeyJson) {
                    // Session was explicitly revoked by Owner
                    return MembershipStatus.Suspended("Your session was revoked by the Owner. Please sign in again.")
                }
                preferencesStore.setSessionEpoch(member.sessionEpoch)
                if (member.publicKeyJson != pubKeyJson) {
                    authDocRef.update(
                        mapOf(
                            "publicKeyJson" to pubKeyJson,
                            "keyFingerprint" to fingerprint,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                }
                ensureGroupAndSlotSync(uid, member.role == "owner", member.slotNumber.toInt())
                val profileExists = db.collection("users").document(uid).get().await().exists()
                return MembershipStatus.Authorized(
                    uid = uid,
                    role = member.role,
                    slotNumber = member.slotNumber.toInt(),
                    sessionEpoch = member.sessionEpoch,
                    needsProfileSetup = !profileExists
                )
            }

            // 2. New verified user: probe fixed slots 1..5 server-side.
            // Firestore rules strictly approve ONLY the matching E.164 phone or owner-assigned email slot.
            val authMethod = if (!user.phoneNumber.isNullOrBlank()) "phone" else "google"
            var claimedSlotNumber: Int? = null
            var claimedRole = "member"

            for (slotNum in 1..5) {
                val slotId = "slot_$slotNum"
                val roleForSlot = if (slotNum == 1) "owner" else "member"
                val slotRef = db.collection("memberSlots").document(slotId)
                val slotSnapshot = try {
                    slotRef.get().await()
                } catch (_: FirebaseFirestoreException) {
                    null
                }

                // If slot already exists, check if assignedEmail matches or try claiming via authMember create
                val existingSlot = slotSnapshot?.toObject(MemberSlot::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                val currentMemberUids = existingSlot?.memberUids?.toMutableList() ?: mutableListOf()
                if (!currentMemberUids.contains(uid) && currentMemberUids.size < 5) {
                    currentMemberUids.add(uid)
                }

                val authPayload = mapOf(
                    "uid" to uid,
                    "slotId" to slotId,
                    "slotNumber" to slotNum,
                    "role" to roleForSlot,
                    "status" to "active",
                    "sessionEpoch" to (existingSlot?.sessionEpoch ?: 1L),
                    "publicKeyJson" to pubKeyJson,
                    "keyFingerprint" to fingerprint,
                    "authMethod" to authMethod,
                    "memberUids" to currentMemberUids,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )

                val claimed = try {
                    authDocRef.set(authPayload).await()
                    true
                } catch (_: FirebaseFirestoreException) {
                    false
                }

                if (claimed) {
                    claimedSlotNumber = slotNum
                    claimedRole = roleForSlot
                    // Upsert slot metadata
                    val slotPayload = mapOf(
                        "slotNumber" to slotNum,
                        "role" to roleForSlot,
                        "status" to "active",
                        "claimedUid" to uid,
                        "displayLabel" to if (slotNum == 1) "Member 1 (Owner)" else "Member $slotNum",
                        "sessionEpoch" to (existingSlot?.sessionEpoch ?: 1L),
                        "memberUids" to currentMemberUids,
                        "createdAt" to (existingSlot?.createdAt ?: FieldValue.serverTimestamp()),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                    try {
                        if (existingSlot == null) {
                            slotRef.set(slotPayload).await()
                        } else {
                            slotRef.update(
                                mapOf(
                                    "claimedUid" to uid,
                                    "memberUids" to currentMemberUids,
                                    "updatedAt" to FieldValue.serverTimestamp()
                                )
                            ).await()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Slot sync warning on $slotId: ${e.message}")
                    }
                    break
                }
            }

            if (claimedSlotNumber == null) {
                return MembershipStatus.Unauthorized(
                    "Access restricted: BUDDIES is strictly limited to five pre-approved OUR GANG members."
                )
            }

            preferencesStore.setSessionEpoch(1L)
            ensureGroupAndSlotSync(uid, claimedRole == "owner", claimedSlotNumber)
            val profileExists = db.collection("users").document(uid).get().await().exists()
            MembershipStatus.Authorized(
                uid = uid,
                role = claimedRole,
                slotNumber = claimedSlotNumber,
                sessionEpoch = 1L,
                needsProfileSetup = !profileExists
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "authorizedMembers/$uid")
            MembershipStatus.Error(e.localizedMessage ?: "Failed to verify membership")
        }
    }

    private suspend fun ensureGroupAndSlotSync(uid: String, isOwner: Boolean, slotNumber: Int) {
        val groupRef = db.collection("groups").document(BuddiesConstants.GROUP_ID)
        val groupSnap = try {
            groupRef.get().await()
        } catch (_: Exception) {
            null
        }
        if (groupSnap == null || !groupSnap.exists()) {
            if (isOwner) {
                val epochKey = cryptoManager.generateNewGroupEpochKeyBase64()
                val pubKeyJson = cryptoManager.getPublicKeyJson()
                val wrapped = cryptoManager.wrapGroupKeyForMember(epochKey, pubKeyJson, 1L)
                cryptoManager.cacheGroupEpochKey(1L, epochKey)
                preferencesStore.saveCachedEpochKey(1L, epochKey)

                val groupPayload = mapOf(
                    "name" to BuddiesConstants.GROUP_NAME_DEFAULT,
                    "photoUrl" to "",
                    "announcement" to "Welcome to OUR GANG — five friends, one private space.",
                    "ownerUid" to uid,
                    "memberUids" to listOf(uid),
                    "suspendedUids" to emptyList<String>(),
                    "maxUploadBytes" to BuddiesConstants.DEFAULT_MAX_UPLOAD_BYTES,
                    "maintenanceMode" to false,
                    "keyEpoch" to 1L,
                    "encryptedGroupKeys" to mapOf(uid to wrapped),
                    "typingUids" to emptyList<String>(),
                    "lastMessagePreview" to "OUR GANG created",
                    "lastMessageSender" to "System",
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                groupRef.set(groupPayload).await()

                // Initialize default 5 slots and ownerSettings
                for (i in 1..5) {
                    val sId = "slot_$i"
                    val sRef = db.collection("memberSlots").document(sId)
                    if (!sRef.get().await().exists()) {
                        sRef.set(
                            mapOf(
                                "slotNumber" to i,
                                "role" to if (i == 1) "owner" else "member",
                                "status" to "active",
                                "claimedUid" to if (i == 1) uid else "",
                                "assignedEmail" to "",
                                "displayLabel" to if (i == 1) "Member 1 (Owner)" else "Member $i",
                                "sessionEpoch" to 1L,
                                "memberUids" to listOf(uid),
                                "createdAt" to FieldValue.serverTimestamp(),
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        ).await()
                    }
                }

                db.collection("ownerSettings").document(BuddiesConstants.OWNER_SETTINGS_DOC)
                    .set(
                        mapOf(
                            "ownerUid" to uid,
                            "maxAttachmentBytes" to BuddiesConstants.DEFAULT_MAX_UPLOAD_BYTES,
                            "maintenanceMode" to false,
                            "maintenanceMessage" to "",
                            "autoCacheCleanDays" to 14L,
                            "allowLargeVideoUploads" to true,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
            }
        } else {
            val currentMembers = (groupSnap.get("memberUids") as? List<*>)
                ?.filterIsInstance<String>()
                ?.toMutableList() ?: mutableListOf()
            if (!currentMembers.contains(uid) && currentMembers.size < BuddiesConstants.MAX_MEMBERS) {
                currentMembers.add(uid)
                groupRef.update(
                    mapOf(
                        "memberUids" to currentMembers,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
                // Sync memberUids across active slots and authorizedMembers
                db.collection("authorizedMembers").document(uid)
                    .update(mapOf("memberUids" to currentMembers, "updatedAt" to FieldValue.serverTimestamp()))
            }
        }
        Log.d(TAG, "Verified slot $slotNumber membership sync")
    }

    suspend fun completeProfileSetup(
        displayName: String,
        about: String,
        photoUrl: String = ""
    ): Result<Unit> {
        val user = auth.currentUser ?: return Result.failure(IllegalStateException("Not signed in"))
        val uid = user.uid
        return try {
            val authDoc = db.collection("authorizedMembers").document(uid).get().await()
                .toObject(AuthorizedMember::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?: return Result.failure(IllegalStateException("Membership not found"))
            val groupDoc = db.collection("groups").document(BuddiesConstants.GROUP_ID).get().await()
            val memberUids = (groupDoc.get("memberUids") as? List<*>)
                ?.filterIsInstance<String>()
                ?.ifEmpty { listOf(uid) } ?: listOf(uid)

            val fingerprint = cryptoManager.getPublicKeyFingerprint()
            val userRef = db.collection("users").document(uid)
            val existing = userRef.get().await().exists()
            if (!existing) {
                userRef.set(
                    mapOf(
                        "uid" to uid,
                        "displayName" to displayName.trim().take(60),
                        "about" to about.trim().take(200),
                        "photoUrl" to photoUrl,
                        "role" to authDoc.role,
                        "online" to true,
                        "lastSeen" to FieldValue.serverTimestamp(),
                        "lastSeenPrivacy" to "EVERYONE",
                        "readReceiptsEnabled" to true,
                        "notificationsMuted" to false,
                        "keyFingerprint" to fingerprint,
                        "memberUids" to memberUids,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                userRef.update(
                    mapOf(
                        "displayName" to displayName.trim().take(60),
                        "about" to about.trim().take(200),
                        "photoUrl" to photoUrl,
                        "online" to true,
                        "lastSeen" to FieldValue.serverTimestamp(),
                        "memberUids" to memberUids,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }

            // Store private masked PII in isolated subcollection
            val maskedPhone = user.phoneNumber?.let { p ->
                if (p.length >= 4) "••••••${p.takeLast(4)}" else ""
            } ?: ""
            val privateRef = userRef.collection("private").document("info")
            if (!privateRef.get().await().exists()) {
                privateRef.set(
                    mapOf(
                        "uid" to uid,
                        "phoneMasked" to maskedPhone,
                        "email" to (user.email ?: ""),
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "users/$uid")
            Result.failure(e)
        }
    }

    fun signOut(
        credentialManager: CredentialManager,
        scope: CoroutineScope,
        onSignOutComplete: () -> Unit = {}
    ) {
        scope.launch {
            withContext(NonCancellable) {
                try {
                    val uid = auth.currentUser?.uid
                    if (!uid.isNullOrBlank()) {
                        try {
                            db.collection("users").document(uid).update(
                                mapOf(
                                    "online" to false,
                                    "lastSeen" to FieldValue.serverTimestamp(),
                                    "updatedAt" to FieldValue.serverTimestamp()
                                )
                            ).await()
                        } catch (_: Exception) { }
                    }
                    credentialManager.clearCredentialState(ClearCredentialStateRequest())
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to clear credential state: ${e.message}")
                } finally {
                    auth.signOut()
                    onSignOutComplete()
                }
            }
        }
    }
}
