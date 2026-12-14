# Keep WebRTC Java classes/methods accessed via JNI from libjingle_peerconnection_so.so
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**

# Keep WorkManager worker instantiated by reflection
-keep class com.guardeye.app.webrtc.TurnRefreshWorker { *; }

# Keep Android service components
-keep class com.guardeye.app.camera.CameraForegroundService { *; }
-keep class com.guardeye.app.alerts.GuardEyeMessagingService { *; }
