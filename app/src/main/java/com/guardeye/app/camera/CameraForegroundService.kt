package com.guardeye.app.camera

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.guardeye.app.GuardEyeApplication
import com.guardeye.app.MainActivity
import com.guardeye.app.R
import com.guardeye.app.alerts.AlertRepository
import com.guardeye.app.alerts.MotionSoundDetector
import com.guardeye.app.model.AlertType
import com.guardeye.app.model.CallSession
import com.guardeye.app.model.DeviceLocation
import com.guardeye.app.webrtc.NetworkMonitor
import com.guardeye.app.webrtc.WebRtcClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.webrtc.PeerConnection
import org.webrtc.SurfaceTextureHelper
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

data class CameraServiceState(
    val isRunning: Boolean = false,
    val statusText: String = "Idle",
    val connectionState: String = "WAITING",
    val useFrontCamera: Boolean = false,
    val motionAlertsEnabled: Boolean = true,
    val micEnabled: Boolean = true,
    val lastLocation: DeviceLocation? = null,
    val lastAlertMessage: String? = null
)

class CameraForegroundService : Service(), LifecycleOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var analysisExecutor: ExecutorService
    private val motionDetector = MotionSoundDetector()
    private val alertRepository by lazy { AlertRepository() }
    private val locationTracker by lazy { LocationTracker(this) }
    private val networkMonitor by lazy { NetworkMonitor(this) }

    private var cameraProvider: ProcessCameraProvider? = null
    private var webRtcClient: WebRtcClient? = null
    private var activeSurfaceHelper: SurfaceTextureHelper? = null
    private var activeSessionId: String? = null
    private var sessionJob: Job? = null
    private var signalingListenerJob: Job? = null
    private var locationJob: Job? = null
    private var turnRefreshJob: Job? = null
    private var networkJob: Job? = null

    private var ownerUid: String = ""
    private var cameraDeviceId: String = ""

    override fun onCreate() {
        super.onCreate()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        analysisExecutor = Executors.newSingleThreadExecutor()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCameraMonitoring()
                return START_NOT_STICKY
            }
            ACTION_SWITCH_CAMERA -> {
                _state.update { it.copy(useFrontCamera = !it.useFrontCamera) }
                bindCameraUseCases()
                return START_STICKY
            }
            ACTION_TOGGLE_MOTION -> {
                _state.update { it.copy(motionAlertsEnabled = !it.motionAlertsEnabled) }
                return START_STICKY
            }
            ACTION_TOGGLE_MIC -> {
                val next = !_state.value.micEnabled
                _state.update { it.copy(micEnabled = next) }
                webRtcClient?.setLocalMicrophoneEnabled(next)
                return START_STICKY
            }
        }

        val app = application as? GuardEyeApplication
        if (app == null || !app.isFirebaseConfigured) {
            stopSelf()
            return START_NOT_STICKY
        }

        val uid = intent?.getStringExtra(EXTRA_OWNER_UID)
            ?: app.authRepository.currentUser?.uid
            ?: run {
                stopSelf()
                return START_NOT_STICKY
            }
        val deviceId = intent?.getStringExtra(EXTRA_DEVICE_ID)
            ?: app.pairingRepository.getOrCreateLocalDeviceId()

        ownerUid = uid
        cameraDeviceId = deviceId

        startInForeground()
        app.pairingRepository.setCameraAutoStartEnabled(true)
        _state.update {
            it.copy(
                isRunning = true,
                statusText = "Waiting for viewer...",
                connectionState = "WAITING"
            )
        }

        serviceScope.launch {
            app.pairingRepository.updateDeviceStatus(cameraDeviceId, "online")
        }
        app.turnCredentialsProvider.schedulePeriodicRefresh()

        startCameraProviderAndBind()
        startSignalingListener(app)
        startLocationUpdates(app)
        observeNetworkChanges(app)

        return START_STICKY
    }

    private fun startInForeground() {
        val notification = buildNotification("GuardEye streaming active")
        val typeFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, typeFlags)
    }

    private fun buildNotification(contentText: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(
            this,
            getString(R.string.camera_notification_channel_id)
        )
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("GuardEye Camera")
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .build()
    }

    private fun startCameraProviderAndBind() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            cameraProvider = runCatching { future.get() }.getOrNull()
            bindCameraUseCases()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCameraUseCases() {
        val provider = cameraProvider ?: return
        val selector = if (_state.value.useFrontCamera) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }

        val imageAnalysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
            .apply {
                setAnalyzer(analysisExecutor) { image ->
                    if (_state.value.motionAlertsEnabled) {
                        val buffer = image.planes.firstOrNull()?.buffer
                        if (buffer != null) {
                            val bytes = ByteArray(buffer.remaining())
                            buffer.get(bytes)
                            if (motionDetector.processLumaFrame(bytes)) {
                                triggerMotionAlert()
                            }
                        }
                    }
                    image.close()
                }
            }

        val surfaceHelper = activeSurfaceHelper
        runCatching {
            provider.unbindAll()
            if (surfaceHelper != null) {
                val preview = Preview.Builder().build().apply {
                    setSurfaceProvider { request ->
                        val res = request.resolution
                        surfaceHelper.setTextureSize(res.width, res.height)
                        val surface = Surface(surfaceHelper.surfaceTexture)
                        request.provideSurface(surface, ContextCompat.getMainExecutor(this@CameraForegroundService)) {
                            surface.release()
                        }
                    }
                }
                provider.bindToLifecycle(this, selector, preview, imageAnalysis)
            } else {
                provider.bindToLifecycle(this, selector, imageAnalysis)
            }
        }
    }

    private fun triggerMotionAlert() {
        if (cameraDeviceId.isBlank()) return
        serviceScope.launch(Dispatchers.IO) {
            alertRepository.reportAlert(cameraDeviceId, AlertType.MOTION)
                .onSuccess {
                    _state.update { it.copy(lastAlertMessage = "Motion alert sent") }
                }
        }
    }

    private fun startSignalingListener(app: GuardEyeApplication) {
        signalingListenerJob?.cancel()
        signalingListenerJob = serviceScope.launch {
            app.signalingClient.observeIncomingSessions(ownerUid, cameraDeviceId).collect { session ->
                if (session != null && session.sessionId != activeSessionId) {
                    handleIncomingSession(app, session)
                }
            }
        }
    }

    private fun handleIncomingSession(app: GuardEyeApplication, session: CallSession) {
        val offer = session.offer ?: return
        cleanupActiveCall()
        activeSessionId = session.sessionId

        sessionJob = serviceScope.launch {
            try {
                _state.update { it.copy(statusText = "Fetching TURN credentials...", connectionState = "CONNECTING") }

                val iceServers = app.turnCredentialsProvider.fetchIceServers()

                _state.update { it.copy(statusText = "Initializing WebRTC...") }
                val client = WebRtcClient(this@CameraForegroundService)
                webRtcClient = client

                client.createPeerConnection(
                    iceServers = iceServers,
                    onIceCandidate = { candidate ->
                        serviceScope.launch(Dispatchers.IO) {
                            runCatching {
                                app.signalingClient.addIceCandidate(
                                    sessionId = session.sessionId,
                                    isCaller = false,
                                    candidate = candidate
                                )
                            }
                        }
                    },
                    onConnectionStateChange = { newState ->
                        serviceScope.launch {
                            if (activeSessionId != session.sessionId) return@launch
                            _state.update {
                                it.copy(
                                    connectionState = newState.name,
                                    statusText = when (newState) {
                                        PeerConnection.PeerConnectionState.CONNECTED -> "Streaming live to viewer"
                                        PeerConnection.PeerConnectionState.DISCONNECTED -> "Connection interrupted"
                                        PeerConnection.PeerConnectionState.FAILED,
                                        PeerConnection.PeerConnectionState.CLOSED -> "Waiting for viewer..."
                                        else -> "Connecting (${newState.name})..."
                                    }
                                )
                            }
                            if (newState == PeerConnection.PeerConnectionState.CLOSED ||
                                newState == PeerConnection.PeerConnectionState.FAILED
                            ) {
                                cleanupActiveCall()
                            }
                        }
                    },
                    onRemoteVideoTrack = {}
                )

                _state.update { it.copy(statusText = "Applying viewer offer...") }
                client.setRemoteDescription(offer)

                val (helper, _) = client.attachCameraVideoTrack()
                activeSurfaceHelper = helper
                client.attachLocalAudioTrack(initiallyEnabled = _state.value.micEnabled)
                bindCameraUseCases()

                _state.update { it.copy(statusText = "Sending camera answer...") }
                val answer = client.createAnswer()
                app.signalingClient.writeAnswer(session.sessionId, answer)
                _state.update { it.copy(statusText = "Answer sent, connecting media...") }

                launch {
                    app.signalingClient.observeRemoteCandidates(session.sessionId, listenForCaller = true)
                        .collect { candidate ->
                            client.addIceCandidate(candidate)
                        }
                }

                launch {
                    app.signalingClient.observeSession(session.sessionId).collect { updated ->
                        if (updated == null || updated.status == "ended") {
                            cleanupActiveCall()
                        } else if (updated.offer != null && updated.offer != offer) {
                            client.setRemoteDescription(updated.offer)
                            val restartAnswer = client.createAnswer()
                            app.signalingClient.writeAnswer(session.sessionId, restartAnswer)
                        }
                    }
                }

                startInCallTurnRefreshLoop(app, client)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _state.update {
                    it.copy(
                        connectionState = "FAILED",
                        statusText = "Error: ${t.localizedMessage ?: t::class.java.simpleName}"
                    )
                }
            }
        }
    }

    private fun startInCallTurnRefreshLoop(app: GuardEyeApplication, client: WebRtcClient) {
        turnRefreshJob?.cancel()
        turnRefreshJob = serviceScope.launch {
            while (isActive) {
                delay(50 * 60 * 1000L) // Refresh before 3600s TTL expires
                runCatching {
                    val refreshed = app.turnCredentialsProvider.fetchIceServers(forceRefresh = true)
                    client.updateIceServers(refreshed)
                }
            }
        }
    }

    private fun observeNetworkChanges(app: GuardEyeApplication) {
        networkJob?.cancel()
        networkJob = serviceScope.launch {
            networkMonitor.observeNetworkChanges().collect {
                val client = webRtcClient ?: return@collect
                runCatching {
                    val refreshed = app.turnCredentialsProvider.fetchIceServers(forceRefresh = true)
                    client.updateIceServers(refreshed)
                }
            }
        }
    }

    private fun startLocationUpdates(app: GuardEyeApplication) {
        locationJob?.cancel()
        locationJob = serviceScope.launch {
            locationTracker.observeLocation().collect { location ->
                _state.update { it.copy(lastLocation = location) }
                app.pairingRepository.updateLocation(cameraDeviceId, location)
            }
        }
    }

    private fun cleanupActiveCall() {
        turnRefreshJob?.cancel()
        turnRefreshJob = null
        sessionJob?.cancel()
        sessionJob = null
        activeSessionId = null
        activeSurfaceHelper = null
        // Rebind CameraX without Preview BEFORE releasing WebRTC SurfaceTextureHelper
        bindCameraUseCases()
        webRtcClient?.release()
        webRtcClient = null
        if (_state.value.isRunning) {
            _state.update {
                it.copy(
                    connectionState = "WAITING",
                    statusText = "Waiting for viewer..."
                )
            }
        }
    }

    private fun stopCameraMonitoring() {
        val app = application as? GuardEyeApplication
        val currentSession = activeSessionId
        cleanupActiveCall()
        signalingListenerJob?.cancel()
        locationJob?.cancel()
        networkJob?.cancel()

        if (app != null && app.isFirebaseConfigured) {
            serviceScope.launch(Dispatchers.IO) {
                if (currentSession != null) {
                    app.signalingClient.endSession(currentSession)
                }
                if (cameraDeviceId.isNotBlank()) {
                    app.pairingRepository.updateDeviceStatus(cameraDeviceId, "offline")
                }
            }
        }

        _state.value = CameraServiceState(isRunning = false, statusText = "Stopped")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        cameraProvider?.unbindAll()
        webRtcClient?.release()
        analysisExecutor.shutdown()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 4101
        const val EXTRA_OWNER_UID = "extra_owner_uid"
        const val EXTRA_DEVICE_ID = "extra_device_id"
        const val ACTION_START = "com.guardeye.app.action.START_CAMERA"
        const val ACTION_STOP = "com.guardeye.app.action.STOP_CAMERA"
        const val ACTION_SWITCH_CAMERA = "com.guardeye.app.action.SWITCH_CAMERA"
        const val ACTION_TOGGLE_MOTION = "com.guardeye.app.action.TOGGLE_MOTION"
        const val ACTION_TOGGLE_MIC = "com.guardeye.app.action.TOGGLE_MIC"

        private val _state = MutableStateFlow(CameraServiceState())
        val serviceState: StateFlow<CameraServiceState> = _state.asStateFlow()

        fun start(context: Context, ownerUid: String, deviceId: String) {
            val intent = Intent(context, CameraForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_OWNER_UID, ownerUid)
                putExtra(EXTRA_DEVICE_ID, deviceId)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun sendAction(context: Context, action: String) {
            val intent = Intent(context, CameraForegroundService::class.java).apply {
                this.action = action
            }
            context.startService(intent)
        }
    }
}
