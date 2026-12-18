package com.example.data.remote

import com.example.model.BuddiesConstants
import com.example.model.CallSession
import com.example.model.CallStatus
import com.example.model.CallType
import com.example.model.IceCandidateRecord
import com.example.security.OperationType
import com.example.security.handleFirestoreError
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class CallRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth
) {
    private fun requireUserId(): String =
        auth.currentUser?.uid ?: throw IllegalStateException("User must be signed in")

    fun observeCalls(): Flow<List<CallSession>> = flow {
        val uid = requireUserId()
        db.collection("calls")
            .whereArrayContains("memberUids", uid)
            .snapshots()
            .map { snap ->
                snap.toObjects(CallSession::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    .sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }
            }
            .collect { emit(it) }
    }

    fun observeCallSession(callId: String): Flow<CallSession?> = flow {
        requireUserId()
        db.collection("calls").document(callId)
            .snapshots()
            .map { it.toObject(CallSession::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
            .collect { emit(it) }
    }

    fun observeIceCandidates(callId: String): Flow<List<IceCandidateRecord>> = flow {
        val uid = requireUserId()
        db.collection("calls").document(callId).collection("iceCandidates")
            .whereArrayContains("memberUids", uid)
            .snapshots()
            .map { snap ->
                snap.toObjects(IceCandidateRecord::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }
            .collect { emit(it) }
    }

    suspend fun startCall(
        callerName: String,
        callType: CallType,
        targetUids: List<String>,
        memberUids: List<String>
    ): Result<String> = try {
        val uid = requireUserId()
        val docRef = db.collection("calls").document()
        docRef.set(
            mapOf(
                "groupId" to BuddiesConstants.GROUP_ID,
                "callerId" to uid,
                "callerName" to callerName.take(60),
                "callType" to callType.name,
                "status" to CallStatus.RINGING.name,
                "targetUids" to targetUids.take(5),
                "activeParticipantUids" to listOf(uid),
                "durationSec" to 0L,
                "memberUids" to memberUids.ifEmpty { listOf(uid) }.take(5),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()
        Result.success(docRef.id)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        handleFirestoreError(e, OperationType.CREATE, "calls")
        Result.failure(e)
    }

    suspend fun publishOffer(callId: String, sdpOffer: String): Result<Unit> = try {
        requireUserId()
        db.collection("calls").document(callId).update(
            mapOf(
                "sdpOffer" to sdpOffer,
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun acceptCallWithAnswer(callId: String, sdpAnswer: String): Result<Unit> = try {
        val uid = requireUserId()
        db.collection("calls").document(callId).update(
            mapOf(
                "status" to CallStatus.ACTIVE.name,
                "sdpAnswer" to sdpAnswer,
                "activeParticipantUids" to FieldValue.arrayUnion(uid),
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun publishIceCandidate(
        callId: String,
        sdpMid: String,
        sdpMLineIndex: Int,
        candidate: String,
        memberUids: List<String>
    ) {
        val uid = auth.currentUser?.uid ?: return
        try {
            db.collection("calls").document(callId).collection("iceCandidates").document().set(
                mapOf(
                    "senderId" to uid,
                    "sdpMid" to sdpMid,
                    "sdpMLineIndex" to sdpMLineIndex,
                    "candidate" to candidate,
                    "memberUids" to memberUids.ifEmpty { listOf(uid) }.take(5),
                    "createdAt" to FieldValue.serverTimestamp()
                )
            ).await()
        } catch (_: Exception) { }
    }

    suspend fun endOrDeclineCall(callId: String, status: CallStatus, durationSec: Long): Result<Unit> = try {
        requireUserId()
        db.collection("calls").document(callId).update(
            mapOf(
                "status" to status.name,
                "durationSec" to durationSec.coerceAtLeast(0L),
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}
