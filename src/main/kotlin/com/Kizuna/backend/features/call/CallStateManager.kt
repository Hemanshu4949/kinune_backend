package com.kizuna.backend.features.call

import com.kizuna.backend.features.call.dto.BufferedIceCandidate
import com.kizuna.backend.features.call.dto.CallState
import com.kizuna.backend.features.call.dto.CallType
import com.kizuna.backend.features.call.dto.PendingCallOfferResponse
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

data class CallSession(
    val callId: UUID,
    val callerId: UUID,
    val calleeId: UUID,
    val callType: CallType,
    @Volatile var state: CallState = CallState.RINGING,
    @Volatile var endedFromState: CallState? = null,
    @Volatile var offerSdp: String? = null,
    val earlyIceCandidates: CopyOnWriteArrayList<BufferedIceCandidate> = CopyOnWriteArrayList(),
    val createdAtMillis: Long = System.currentTimeMillis(),
    @Volatile var timeoutFuture: ScheduledFuture<*>? = null
) {
    fun isParticipant(userId: UUID): Boolean = userId == callerId || userId == calleeId

    fun otherParticipant(userId: UUID): UUID = if (userId == callerId) calleeId else callerId
}

sealed class StartCallResult {
    data class Created(val session: CallSession) : StartCallResult()
    data object CalleeBusy : StartCallResult()
    data object CallerBusy : StartCallResult()
    data object CapacityExceeded : StartCallResult()
    data object DuplicateCallId : StartCallResult()
}

/**
 * Lightweight, bounded, thread-safe in-memory call state store optimized for low-RAM EC2.
 * Stores no ephemeral SDP/ICE data in PostgreSQL and guarantees eviction on end, reject,
 * cancel, disconnect, or 45-second ringing timeout.
 */
@Component
class CallStateManager(
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "call-timeout-scheduler").apply { isDaemon = true }
    },
    private val ringTimeoutMillis: Long = DEFAULT_RING_TIMEOUT_MILLIS,
    private val maxActiveCalls: Int = DEFAULT_MAX_ACTIVE_CALLS,
    private val maxBufferedIceCandidates: Int = DEFAULT_MAX_BUFFERED_ICE_CANDIDATES
) {

    private val logger = LoggerFactory.getLogger(CallStateManager::class.java)

    private val stateLock = Any()
    private val calls = ConcurrentHashMap<UUID, CallSession>()
    private val userToCallId = ConcurrentHashMap<UUID, UUID>()

    companion object {
        const val DEFAULT_RING_TIMEOUT_MILLIS = 45_000L
        const val DEFAULT_MAX_ACTIVE_CALLS = 10_000
        const val DEFAULT_MAX_BUFFERED_ICE_CANDIDATES = 50
    }

    @PreDestroy
    fun shutdown() {
        calls.values.forEach { it.timeoutFuture?.cancel(false) }
        calls.clear()
        userToCallId.clear()
        scheduler.shutdownNow()
    }

    fun tryStartCall(
        callId: UUID,
        callerId: UUID,
        calleeId: UUID,
        callType: CallType,
        offerSdp: String,
        onTimeout: (CallSession) -> Unit
    ): StartCallResult {
        synchronized(stateLock) {
            if (calls.containsKey(callId)) {
                return StartCallResult.DuplicateCallId
            }
            if (calls.size >= maxActiveCalls) {
                logger.warn("Call state manager capacity reached ({}); rejecting callId {}", maxActiveCalls, callId)
                return StartCallResult.CapacityExceeded
            }
            if (userToCallId.containsKey(callerId)) {
                return StartCallResult.CallerBusy
            }
            if (userToCallId.containsKey(calleeId)) {
                return StartCallResult.CalleeBusy
            }

            val session = CallSession(
                callId = callId,
                callerId = callerId,
                calleeId = calleeId,
                callType = callType,
                state = CallState.RINGING,
                offerSdp = offerSdp
            )

            calls[callId] = session
            userToCallId[callerId] = callId
            userToCallId[calleeId] = callId

            session.timeoutFuture = scheduler.schedule({
                val timedOutSession = expireIfStillRinging(callId)
                if (timedOutSession != null) {
                    try {
                        onTimeout(timedOutSession)
                    } catch (e: Exception) {
                        logger.error("Error in call timeout handler for callId {}", callId, e)
                    }
                }
            }, ringTimeoutMillis, TimeUnit.MILLISECONDS)

            return StartCallResult.Created(session)
        }
    }

    fun getCall(callId: UUID): CallSession? = calls[callId]

    fun getActiveCallForUser(userId: UUID): CallSession? {
        val callId = userToCallId[userId] ?: return null
        return calls[callId]
    }

    fun isUserInCall(userId: UUID): Boolean = userToCallId.containsKey(userId)

    fun activeCallCount(): Int = calls.size

    fun transitionToActive(callId: UUID, calleeId: UUID): CallSession? {
        synchronized(stateLock) {
            val session = calls[callId] ?: return null
            if (session.calleeId != calleeId || session.state != CallState.RINGING) {
                return null
            }

            session.state = CallState.ACTIVE
            session.timeoutFuture?.cancel(false)
            session.timeoutFuture = null
            // Release cold-start buffers immediately once answered
            session.offerSdp = null
            session.earlyIceCandidates.clear()
            return session
        }
    }

    fun bufferEarlyIceCandidate(callId: UUID, candidate: BufferedIceCandidate): Boolean {
        val session = calls[callId] ?: return false
        if (session.state != CallState.RINGING) return false
        if (session.earlyIceCandidates.size >= maxBufferedIceCandidates) {
            logger.debug("Early ICE candidate buffer full for callId {}; dropping oldest", callId)
            return false
        }
        session.earlyIceCandidates.add(candidate)
        return true
    }

    fun consumePendingOffer(callId: UUID, requesterId: UUID): PendingCallOfferResponse? {
        synchronized(stateLock) {
            val session = calls[callId] ?: return null
            if (session.calleeId != requesterId || session.state != CallState.RINGING) {
                return null
            }
            val sdp = session.offerSdp ?: return null
            val drainedCandidates = session.earlyIceCandidates.toList()
            session.earlyIceCandidates.clear()

            return PendingCallOfferResponse(
                callId = session.callId,
                callerId = session.callerId,
                calleeId = session.calleeId,
                callType = session.callType,
                sdp = sdp,
                earlyIceCandidates = drainedCandidates,
                createdAtMillis = session.createdAtMillis
            )
        }
    }

    fun endCall(callId: UUID): CallSession? {
        synchronized(stateLock) {
            val session = calls.remove(callId) ?: return null
            session.endedFromState = session.state
            session.state = CallState.ENDED
            session.timeoutFuture?.cancel(false)
            session.timeoutFuture = null
            session.offerSdp = null
            session.earlyIceCandidates.clear()
            userToCallId.remove(session.callerId, callId)
            userToCallId.remove(session.calleeId, callId)
            return session
        }
    }

    fun endCallForUser(userId: UUID): CallSession? {
        synchronized(stateLock) {
            val callId = userToCallId[userId] ?: return null
            return endCall(callId)
        }
    }

    private fun expireIfStillRinging(callId: UUID): CallSession? {
        synchronized(stateLock) {
            val session = calls[callId] ?: return null
            if (session.state != CallState.RINGING) {
                return null
            }
            return endCall(callId)
        }
    }
}
