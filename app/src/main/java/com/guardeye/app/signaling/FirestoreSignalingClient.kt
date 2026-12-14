package com.guardeye.app.signaling

import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.guardeye.app.model.CallSession
import com.guardeye.app.model.IceCandidateData
import com.guardeye.app.model.SessionDescriptionData
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import java.util.UUID

class FirestoreSignalingClient(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {
    suspend fun createSessionWithOffer(
        ownerUid: String,
        callerDeviceId: String,
        calleeDeviceId: String,
        offer: SessionDescriptionData
    ): String {
        val sessionId = UUID.randomUUID().toString()
        val payload = mapOf(
            "ownerUid" to ownerUid,
            "callerDeviceId" to callerDeviceId,
            "calleeDeviceId" to calleeDeviceId,
            "offer" to mapOf(
                "sdp" to offer.sdp,
                "type" to offer.type
            ),
            "status" to "pending",
            "createdAt" to FieldValue.serverTimestamp()
        )
        firestore.collection(COLLECTION_SESSIONS)
            .document(sessionId)
            .set(payload)
            .await()
        return sessionId
    }

    suspend fun writeOffer(sessionId: String, offer: SessionDescriptionData) {
        firestore.collection(COLLECTION_SESSIONS)
            .document(sessionId)
            .update(
                mapOf(
                    "offer" to mapOf(
                        "sdp" to offer.sdp,
                        "type" to offer.type
                    )
                )
            )
            .await()
    }

    suspend fun writeAnswer(sessionId: String, answer: SessionDescriptionData) {
        firestore.collection(COLLECTION_SESSIONS)
            .document(sessionId)
            .update(
                mapOf(
                    "answer" to mapOf(
                        "sdp" to answer.sdp,
                        "type" to answer.type
                    ),
                    "status" to "active"
                )
            )
            .await()
    }

    suspend fun addIceCandidate(
        sessionId: String,
        isCaller: Boolean,
        candidate: IceCandidateData
    ) {
        val subcollection = if (isCaller) SUBCOLLECTION_CALLER_CANDIDATES else SUBCOLLECTION_CALLEE_CANDIDATES
        firestore.collection(COLLECTION_SESSIONS)
            .document(sessionId)
            .collection(subcollection)
            .add(
                mapOf(
                    "sdpMid" to candidate.sdpMid,
                    "sdpMLineIndex" to candidate.sdpMLineIndex,
                    "candidate" to candidate.candidate
                )
            )
            .await()
    }

    fun observeIncomingSessions(ownerUid: String, calleeDeviceId: String): Flow<CallSession?> = callbackFlow {
        val registration = firestore.collection(COLLECTION_SESSIONS)
            .whereEqualTo("ownerUid", ownerUid)
            .addSnapshotListener { snapshot, error ->
                if (error != null) return@addSnapshotListener
                val pending = snapshot?.documents.orEmpty()
                    .mapNotNull { doc -> doc.toCallSession() }
                    .filter { it.calleeDeviceId == calleeDeviceId && it.status == "pending" && it.offer != null }
                    .maxByOrNull { it.createdAtMillis }
                trySend(pending)
            }
        awaitClose { registration.remove() }
    }

    fun observeSession(sessionId: String): Flow<CallSession?> = callbackFlow {
        val registration = firestore.collection(COLLECTION_SESSIONS)
            .document(sessionId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) return@addSnapshotListener
                trySend(snapshot?.takeIf { it.exists() }?.toCallSession())
            }
        awaitClose { registration.remove() }
    }

    fun observeRemoteCandidates(sessionId: String, listenForCaller: Boolean): Flow<IceCandidateData> =
        callbackFlow {
            val subcollection =
                if (listenForCaller) SUBCOLLECTION_CALLER_CANDIDATES else SUBCOLLECTION_CALLEE_CANDIDATES
            val registration = firestore.collection(COLLECTION_SESSIONS)
                .document(sessionId)
                .collection(subcollection)
                .addSnapshotListener { snapshot, error ->
                    if (error != null || snapshot == null) return@addSnapshotListener
                    for (change in snapshot.documentChanges) {
                        if (change.type == DocumentChange.Type.ADDED) {
                            val doc = change.document
                            val candidate = doc.getString("candidate") ?: continue
                            val sdpMid = doc.getString("sdpMid") ?: ""
                            val sdpMLineIndex = (doc.getLong("sdpMLineIndex") ?: 0L).toInt()
                            trySend(
                                IceCandidateData(
                                    sdpMid = sdpMid,
                                    sdpMLineIndex = sdpMLineIndex,
                                    candidate = candidate
                                )
                            )
                        }
                    }
                }
            awaitClose { registration.remove() }
        }

    suspend fun endSession(sessionId: String) {
        runCatching {
            val sessionRef = firestore.collection(COLLECTION_SESSIONS).document(sessionId)
            sessionRef.update("status", "ended").await()
            deleteSubcollection(sessionRef.collection(SUBCOLLECTION_CALLER_CANDIDATES))
            deleteSubcollection(sessionRef.collection(SUBCOLLECTION_CALLEE_CANDIDATES))
            sessionRef.delete().await()
        }
    }

    private suspend fun deleteSubcollection(collectionRef: com.google.firebase.firestore.CollectionReference) {
        val docs = collectionRef.get().await()
        for (doc in docs.documents) {
            doc.reference.delete().await()
        }
    }

    private fun com.google.firebase.firestore.DocumentSnapshot.toCallSession(): CallSession? {
        val offerMap = get("offer") as? Map<*, *>
        val answerMap = get("answer") as? Map<*, *>
        return CallSession(
            sessionId = id,
            ownerUid = getString("ownerUid") ?: "",
            callerDeviceId = getString("callerDeviceId") ?: "",
            calleeDeviceId = getString("calleeDeviceId") ?: "",
            offer = offerMap?.let {
                val sdp = it["sdp"] as? String ?: return@let null
                val type = it["type"] as? String ?: return@let null
                SessionDescriptionData(sdp = sdp, type = type)
            },
            answer = answerMap?.let {
                val sdp = it["sdp"] as? String ?: return@let null
                val type = it["type"] as? String ?: return@let null
                SessionDescriptionData(sdp = sdp, type = type)
            },
            status = getString("status") ?: "pending",
            createdAtMillis = getTimestamp("createdAt")?.toDate()?.time ?: 0L
        )
    }

    companion object {
        private const val COLLECTION_SESSIONS = "sessions"
        private const val SUBCOLLECTION_CALLER_CANDIDATES = "callerCandidates"
        private const val SUBCOLLECTION_CALLEE_CANDIDATES = "calleeCandidates"
    }
}
