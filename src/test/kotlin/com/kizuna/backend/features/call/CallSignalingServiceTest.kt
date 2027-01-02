package com.kizuna.backend.features.call

import com.kizuna.backend.core.common.config.WebSocketPresenceService
import com.kizuna.backend.features.call.dto.CallActionPayload
import com.kizuna.backend.features.call.dto.CallAnswerPayload
import com.kizuna.backend.features.call.dto.CallCancelReason
import com.kizuna.backend.features.call.dto.CallOfferPayload
import com.kizuna.backend.features.call.dto.CallRejectPayload
import com.kizuna.backend.features.call.dto.CallSignalEvent
import com.kizuna.backend.features.call.dto.CallSignalType
import com.kizuna.backend.features.call.dto.CallType
import com.kizuna.backend.features.call.dto.IceCandidatePayload
import com.kizuna.backend.features.notification.FcmNotificationService
import com.kizuna.backend.features.user.UserRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.messaging.simp.SimpMessagingTemplate
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CallSignalingServiceTest {

    private val presenceService = mock(WebSocketPresenceService::class.java)
    private val fcmNotificationService = mock(FcmNotificationService::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val messagingTemplate = mock(SimpMessagingTemplate::class.java)
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "test-call-scheduler").apply { isDaemon = true }
    }

    private fun createService(ringTimeoutMillis: Long = 45_000L): Pair<CallSignalingService, CallStateManager> {
        val stateManager = CallStateManager(
            scheduler = scheduler,
            ringTimeoutMillis = ringTimeoutMillis
        )
        val service = CallSignalingService(
            callStateManager = stateManager,
            presenceService = presenceService,
            fcmNotificationService = fcmNotificationService,
            userRepository = userRepository,
            messagingTemplate = messagingTemplate
        )
        return service to stateManager
    }

    @AfterEach
    fun tearDown() {
        scheduler.shutdownNow()
    }

    @Test
    fun `online callee receives INCOMING_CALL over WebSocket and no FCM push`() {
        val (service, stateManager) = createService()
        val callerId = UUID.randomUUID()
        val calleeId = UUID.randomUUID()
        val callId = UUID.randomUUID()

        `when`(userRepository.existsById(calleeId)).thenReturn(true)
        `when`(presenceService.isUserOnline(calleeId)).thenReturn(true)

        service.initiateCall(
            callerId,
            CallOfferPayload(callId = callId, calleeId = calleeId, callType = CallType.VIDEO, sdp = "v=0-offer")
        )

        val eventCaptor = ArgumentCaptor.forClass(CallSignalEvent::class.java)
        verify(messagingTemplate).convertAndSendToUser(
            eq(calleeId.toString()),
            eq(CallSignalingService.USER_CALL_QUEUE),
            eventCaptor.capture()
        )
        assertEquals(CallSignalType.INCOMING_CALL, eventCaptor.value.type)
        assertEquals(callId, eventCaptor.value.callId)
        assertEquals(callerId, eventCaptor.value.callerId)
        assertEquals(CallType.VIDEO, eventCaptor.value.callType)
        assertEquals("v=0-offer", eventCaptor.value.sdp)

        verify(fcmNotificationService, never()).sendCallWakeUpPush(
            anyUUID(), anyUUID(), anyUUID(), safeAnyString(), anyLong()
        )
        assertEquals(1, stateManager.activeCallCount())
    }

    @Test
    fun `offline callee triggers privacy-first data-only FCM wake-up and buffers offer`() {
        val (service, stateManager) = createService()
        val callerId = UUID.randomUUID()
        val calleeId = UUID.randomUUID()
        val callId = UUID.randomUUID()

        `when`(userRepository.existsById(calleeId)).thenReturn(true)
        `when`(presenceService.isUserOnline(calleeId)).thenReturn(false)

        service.initiateCall(
            callerId,
            CallOfferPayload(callId = callId, calleeId = calleeId, callType = CallType.VOICE, sdp = "v=0-offline-offer")
        )

        verify(fcmNotificationService).sendCallWakeUpPush(
            safeEq(calleeId),
            safeEq(callId),
            safeEq(callerId),
            safeEq("VOICE"),
            anyLong()
        )
        verify(messagingTemplate, never()).convertAndSendToUser(
            safeEq(calleeId.toString()),
            safeEq(CallSignalingService.USER_CALL_QUEUE),
            safeAny()
        )
        assertEquals(1, stateManager.activeCallCount())
    }

    @Test
    fun `early ICE candidates are buffered while callee is offline and drained on cold-start fetch`() {
        val (service, _) = createService()
        val callerId = UUID.randomUUID()
        val calleeId = UUID.randomUUID()
        val callId = UUID.randomUUID()

        `when`(userRepository.existsById(calleeId)).thenReturn(true)
        `when`(presenceService.isUserOnline(calleeId)).thenReturn(false)

        service.initiateCall(
            callerId,
            CallOfferPayload(callId = callId, calleeId = calleeId, callType = CallType.VIDEO, sdp = "v=0-cold-offer")
        )

        service.handleIceCandidate(
            callerId,
            IceCandidatePayload(callId = callId, candidate = "candidate:1", sdpMid = "0", sdpMLineIndex = 0)
        )
        service.handleIceCandidate(
            callerId,
            IceCandidatePayload(callId = callId, candidate = "candidate:2", sdpMid = "1", sdpMLineIndex = 1)
        )

        // Caller cannot consume callee's pending offer
        assertNull(service.getPendingOffer(callId, callerId))

        // Callee wakes up and fetches pending offer + early ICE
        val pending = service.getPendingOffer(callId, calleeId)
        assertNotNull(pending)
        assertEquals("v=0-cold-offer", pending!!.sdp)
        assertEquals(2, pending.earlyIceCandidates.size)
        assertEquals("candidate:1", pending.earlyIceCandidates[0].candidate)
        assertEquals("candidate:2", pending.earlyIceCandidates[1].candidate)

        // Subsequent fetch returns empty early ICE list (already drained)
        val secondFetch = service.getPendingOffer(callId, calleeId)
        assertNotNull(secondFetch)
        assertTrue(secondFetch!!.earlyIceCandidates.isEmpty())
    }

    @Test
    fun `busy callee rejects second caller with CALL_BUSY and does not trigger FCM`() {
        val (service, _) = createService()
        val caller1 = UUID.randomUUID()
        val caller2 = UUID.randomUUID()
        val callee = UUID.randomUUID()

        `when`(userRepository.existsById(callee)).thenReturn(true)
        `when`(presenceService.isUserOnline(callee)).thenReturn(true)

        service.initiateCall(
            caller1,
            CallOfferPayload(callId = UUID.randomUUID(), calleeId = callee, callType = CallType.VOICE, sdp = "offer-1")
        )

        val secondCallId = UUID.randomUUID()
        service.initiateCall(
            caller2,
            CallOfferPayload(callId = secondCallId, calleeId = callee, callType = CallType.VIDEO, sdp = "offer-2")
        )

        val captor = ArgumentCaptor.forClass(CallSignalEvent::class.java)
        verify(messagingTemplate).convertAndSendToUser(
            eq(caller2.toString()),
            eq(CallSignalingService.USER_CALL_QUEUE),
            captor.capture()
        )
        assertEquals(CallSignalType.CALL_BUSY, captor.value.type)
        assertEquals(secondCallId, captor.value.callId)
        verify(fcmNotificationService, never()).sendCallWakeUpPush(
            anyUUID(), anyUUID(), anyUUID(), safeAnyString(), anyLong()
        )
    }

    @Test
    fun `CALL_CANCEL evicts call state and dispatches CALL_CANCELLED FCM push`() {
        val (service, stateManager) = createService()
        val callerId = UUID.randomUUID()
        val calleeId = UUID.randomUUID()
        val callId = UUID.randomUUID()

        `when`(userRepository.existsById(calleeId)).thenReturn(true)
        `when`(presenceService.isUserOnline(calleeId)).thenReturn(true)

        service.initiateCall(
            callerId,
            CallOfferPayload(callId = callId, calleeId = calleeId, callType = CallType.VOICE, sdp = "offer")
        )

        service.handleCancel(callerId, CallActionPayload(callId = callId))

        assertEquals(0, stateManager.activeCallCount())
        verify(fcmNotificationService).sendCallCancelledPush(
            safeEq(calleeId),
            safeEq(callId),
            safeEq(CallCancelReason.CANCELLED.name)
        )
    }

    @Test
    fun `ringing timeout transitions call to ENDED, notifies caller with CALL_TIMEOUT, and sends CALL_CANCELLED push`() {
        val latch = CountDownLatch(1)
        val stateManager = CallStateManager(
            scheduler = scheduler,
            ringTimeoutMillis = 80L
        )
        val service = CallSignalingService(
            callStateManager = stateManager,
            presenceService = presenceService,
            fcmNotificationService = fcmNotificationService,
            userRepository = userRepository,
            messagingTemplate = messagingTemplate
        )

        val callerId = UUID.randomUUID()
        val calleeId = UUID.randomUUID()
        val callId = UUID.randomUUID()

        val result = stateManager.tryStartCall(
            callId = callId,
            callerId = callerId,
            calleeId = calleeId,
            callType = CallType.VIDEO,
            offerSdp = "offer-timeout",
            onTimeout = { timedOut ->
                service.handleRingTimeout(timedOut)
                latch.countDown()
            }
        )
        assertTrue(result is StartCallResult.Created)
        assertTrue(latch.await(2, TimeUnit.SECONDS), "Timeout callback should fire")
        assertEquals(0, stateManager.activeCallCount())

        val captor = ArgumentCaptor.forClass(CallSignalEvent::class.java)
        verify(messagingTemplate).convertAndSendToUser(
            eq(callerId.toString()),
            eq(CallSignalingService.USER_CALL_QUEUE),
            captor.capture()
        )
        assertEquals(CallSignalType.CALL_TIMEOUT, captor.value.type)
        assertEquals(callId, captor.value.callId)

        verify(fcmNotificationService).sendCallCancelledPush(
            safeEq(calleeId),
            safeEq(callId),
            safeEq(CallCancelReason.TIMEOUT.name)
        )
    }

    @Test
    fun `unauthorized participant is rejected on answer, ice, reject, cancel, and end`() {
        val (service, stateManager) = createService()
        val callerId = UUID.randomUUID()
        val calleeId = UUID.randomUUID()
        val intruderId = UUID.randomUUID()
        val callId = UUID.randomUUID()

        `when`(userRepository.existsById(calleeId)).thenReturn(true)
        `when`(presenceService.isUserOnline(calleeId)).thenReturn(true)

        service.initiateCall(
            callerId,
            CallOfferPayload(callId = callId, calleeId = calleeId, callType = CallType.VOICE, sdp = "offer")
        )

        service.handleAnswer(intruderId, CallAnswerPayload(callId = callId, sdp = "fake-answer"))
        service.handleIceCandidate(intruderId, IceCandidatePayload(callId = callId, candidate = "fake-ice"))
        service.handleReject(intruderId, CallRejectPayload(callId = callId))
        service.handleCancel(intruderId, CallActionPayload(callId = callId))
        service.handleEnd(intruderId, CallActionPayload(callId = callId))

        // Call must remain intact and unaffected
        assertEquals(1, stateManager.activeCallCount())
        verify(fcmNotificationService, never()).sendCallCancelledPush(anyUUID(), anyUUID(), safeAnyString())
    }

    @Test
    fun `self-call is rejected without creating call state`() {
        val (service, stateManager) = createService()
        val userId = UUID.randomUUID()

        service.initiateCall(
            userId,
            CallOfferPayload(callId = UUID.randomUUID(), calleeId = userId, callType = CallType.VOICE, sdp = "offer")
        )

        assertEquals(0, stateManager.activeCallCount())
        val captor = ArgumentCaptor.forClass(CallSignalEvent::class.java)
        verify(messagingTemplate).convertAndSendToUser(
            eq(userId.toString()),
            eq(CallSignalingService.USER_CALL_QUEUE),
            captor.capture()
        )
        assertEquals(CallSignalType.CALL_ERROR, captor.value.type)
    }

    @Test
    fun `disconnect of caller while ringing evicts call, notifies callee, and sends CALL_CANCELLED push`() {
        val (service, stateManager) = createService()
        val callerId = UUID.randomUUID()
        val calleeId = UUID.randomUUID()
        val callId = UUID.randomUUID()

        `when`(userRepository.existsById(calleeId)).thenReturn(true)
        `when`(presenceService.isUserOnline(calleeId)).thenReturn(false)

        service.initiateCall(
            callerId,
            CallOfferPayload(callId = callId, calleeId = calleeId, callType = CallType.VIDEO, sdp = "offer")
        )

        service.handleUserDisconnect(callerId)

        assertEquals(0, stateManager.activeCallCount())
        verify(fcmNotificationService).sendCallCancelledPush(
            safeEq(calleeId),
            safeEq(callId),
            safeEq(CallCancelReason.CANCELLED.name)
        )
    }

    @Test
    fun `disconnect of participant during active call evicts call and notifies peer without CALL_CANCELLED push`() {
        val (service, stateManager) = createService()
        val callerId = UUID.randomUUID()
        val calleeId = UUID.randomUUID()
        val callId = UUID.randomUUID()

        `when`(userRepository.existsById(calleeId)).thenReturn(true)
        `when`(presenceService.isUserOnline(calleeId)).thenReturn(true)

        service.initiateCall(
            callerId,
            CallOfferPayload(callId = callId, calleeId = calleeId, callType = CallType.VOICE, sdp = "offer")
        )
        service.handleAnswer(calleeId, CallAnswerPayload(callId = callId, sdp = "answer"))

        service.handleUserDisconnect(callerId)

        assertEquals(0, stateManager.activeCallCount())
        verify(fcmNotificationService, never()).sendCallCancelledPush(anyUUID(), anyUUID(), safeAnyString())
    }

    @Test
    fun `ice servers endpoint returns default public Google STUN when TURN is unconfigured`() {
        val (service, _) = createService()
        val controller = CallController(
            callSignalingService = service,
            stunUrl = "stun:stun.l.google.com:19302",
            turnUrls = "",
            turnUsername = "",
            turnCredential = ""
        )

        val response = controller.getIceServers(principal = null, userIdHeader = UUID.randomUUID().toString())
        assertEquals(200, response.statusCode.value())
        val servers = response.body!!["iceServers"]!!
        assertEquals(1, servers.size)
        assertEquals(listOf("stun:stun.l.google.com:19302"), servers[0].urls)
        assertNull(servers[0].username)
        assertNull(servers[0].credential)
    }

    @Test
    fun `ice servers endpoint includes TURN config when env vars are set`() {
        val (service, _) = createService()
        val controller = CallController(
            callSignalingService = service,
            stunUrl = "stun:stun.l.google.com:19302",
            turnUrls = "turn:turn.example.com:3478,turns:turn.example.com:5349",
            turnUsername = "turn-user",
            turnCredential = "turn-secret"
        )

        val response = controller.getIceServers(principal = null, userIdHeader = UUID.randomUUID().toString())
        assertEquals(200, response.statusCode.value())
        val servers = response.body!!["iceServers"]!!
        assertEquals(2, servers.size)
        assertEquals(listOf("turn:turn.example.com:3478", "turns:turn.example.com:5349"), servers[1].urls)
        assertEquals("turn-user", servers[1].username)
        assertEquals("turn-secret", servers[1].credential)
    }

    @Test
    fun `FCM call wake-up and cancel messages are data-only, high-priority, with 30s TTL and no PII`() {
        val fcmService = FcmNotificationService(userRepository)
        val callId = UUID.randomUUID()
        val callerId = UUID.randomUUID()

        val wakeMessage = fcmService.buildCallWakeUpMessage("fcm-token-123", callId, callerId, "VIDEO", 1700000000000L)
        val cancelMessage = fcmService.buildCallCancelledMessage("fcm-token-123", callId, "CANCELLED")

        // Verify via reflection on Firebase Message fields (no live Firebase needed)
        val dataField = wakeMessage.javaClass.getDeclaredField("data").apply { isAccessible = true }
        val notificationField = wakeMessage.javaClass.getDeclaredField("notification").apply { isAccessible = true }
        val androidConfigField = wakeMessage.javaClass.getDeclaredField("androidConfig").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val wakeData = dataField.get(wakeMessage) as Map<String, String>
        assertNull(notificationField.get(wakeMessage), "INCOMING_CALL FCM push must be data-only (no notification payload)")
        assertEquals("INCOMING_CALL", wakeData["type"])
        assertEquals(callId.toString(), wakeData["callId"])
        assertEquals(callerId.toString(), wakeData["callerId"])
        assertEquals("VIDEO", wakeData["callType"])
        assertEquals("1700000000000", wakeData["timestamp"])
        assertEquals(5, wakeData.size, "Payload must contain only opaque IDs and metadata, no PII")

        val wakeAndroidConfig = androidConfigField.get(wakeMessage)
        val ttlField = wakeAndroidConfig.javaClass.getDeclaredField("ttl").apply { isAccessible = true }
        val priorityField = wakeAndroidConfig.javaClass.getDeclaredField("priority").apply { isAccessible = true }
        assertEquals("30s", ttlField.get(wakeAndroidConfig))
        assertEquals("high", priorityField.get(wakeAndroidConfig))

        @Suppress("UNCHECKED_CAST")
        val cancelData = dataField.get(cancelMessage) as Map<String, String>
        assertNull(notificationField.get(cancelMessage), "CALL_CANCELLED FCM push must be data-only")
        assertEquals("CALL_CANCELLED", cancelData["type"])
        assertEquals(callId.toString(), cancelData["callId"])
        assertEquals("CANCELLED", cancelData["reason"])
    }

    private fun anyUUID(): UUID = any(UUID::class.java) ?: UUID.randomUUID()
    private fun safeAnyString(): String = anyString() ?: ""
    private fun safeAny(): Any = any() ?: Any()
    private fun <T> safeEq(value: T): T = eq(value) ?: value
}

