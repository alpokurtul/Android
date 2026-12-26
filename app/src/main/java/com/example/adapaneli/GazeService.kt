package com.example.adapaneli

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Ön kamerayla kullanıcının kameraya baktığını izler. Her iki göz de açık ve
 * baş kameraya dönükken bir süre kalırsa IslandService'e paneli açmasını söyler.
 *
 * Not: Bu bir bakış yönü (iris) ölçümü değil. Yüz ve göz noktaları üzerinden
 * baş yönü ve göz açıklığı kullanılır; kameraya gerçekten bakıp bakmadığını
 * yaklaşık olarak anlar.
 */
class GazeService : LifecycleService() {

    private lateinit var analysisExecutor: ExecutorService
    private var detector: FaceDetector? = null
    private var provider: ProcessCameraProvider? = null

    // Yalnızca ana iş parçacığında değişir (analiz sonuçları ana iş parçacığına döner).
    private var lastAnalysisAt = 0L
    private var lookingSince = 0L
    private var lastLookingAt = 0L
    private var triggered = false

    override fun onCreate() {
        super.onCreate()
        running = true
        analysisExecutor = Executors.newSingleThreadExecutor()
        detector = FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .setMinFaceSize(0.3f)
                .build()
        )
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.gaze_channel),
                NotificationManager.IMPORTANCE_LOW
            )
        )
    }

    // LifecycleService.onBind parametresi null olmayan Intent alır; imza buna uymalı.
    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)

        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        // Ön planda başlatılan servis hemen startForeground çağırmalı; yoksa sistem çöker.
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            )
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (provider == null) startCamera()
        return START_NOT_STICKY
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val cp = future.get()
                provider = cp
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setTargetResolution(Size(480, 640))
                    .build()
                analysis.setAnalyzer(analysisExecutor) { proxy -> analyze(proxy) }
                cp.unbindAll()
                cp.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
            } catch (e: Exception) {
                // Ön kamera yok ya da başka uygulama kullanıyor.
                stopSelf()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    // ImageProxy.getImage() CameraX'te deneysel API; bu çağrı için açıkça onaylıyoruz.
    @OptIn(ExperimentalGetImage::class)
    private fun analyze(proxy: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        val media = proxy.image
        val d = detector
        if (media == null || d == null || now - lastAnalysisAt < ANALYSIS_INTERVAL_MS) {
            proxy.close()
            return
        }
        lastAnalysisAt = now

        val input = try {
            InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
        } catch (e: IllegalArgumentException) {
            proxy.close()
            return
        }

        // Sonuçlar ana iş parçacığına döner; kare her durumda kapatılır.
        d.process(input)
            .addOnSuccessListener { faces ->
                onLooking(isLookingAtCamera(faces), SystemClock.elapsedRealtime())
            }
            .addOnCompleteListener { proxy.close() }
    }

    /** İki göz açık ve baş kameraya yakınken true. */
    private fun isLookingAtCamera(faces: List<Face>): Boolean {
        if (faces.size != 1) return false
        val face = faces[0]
        if (face.getLandmark(FaceLandmark.LEFT_EYE) == null) return false
        if (face.getLandmark(FaceLandmark.RIGHT_EYE) == null) return false
        val leftOpen = face.leftEyeOpenProbability ?: return false
        val rightOpen = face.rightEyeOpenProbability ?: return false
        if (leftOpen < EYE_OPEN_MIN || rightOpen < EYE_OPEN_MIN) return false
        return abs(face.headEulerAngleY) <= HEAD_ANGLE_MAX &&
            abs(face.headEulerAngleX) <= HEAD_ANGLE_MAX
    }

    /**
     * Bakış süreklilik kontrolü. Kısa göz kırpmaları (GAP_MS'den kısa) bakışı bozmaz.
     * Tetiklendikten sonra kullanıcı REARM_MS boyunca bakmayı bırakmalı ki yeniden tetiklensin.
     */
    private fun onLooking(looking: Boolean, now: Long) {
        if (looking) {
            if (lookingSince == 0L) lookingSince = now
            lastLookingAt = now
            if (!triggered && now - lookingSince >= HOLD_MS) {
                triggered = true
                triggerIsland()
            }
        } else {
            if (now - lastLookingAt > GAP_MS) lookingSince = 0L
            if (triggered && now - lastLookingAt >= REARM_MS) triggered = false
        }
    }

    private fun triggerIsland() {
        runCatching {
            startService(
                Intent(this, IslandService::class.java)
                    .setAction(IslandService.ACTION_GAZE_SHOW)
            )
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, GazeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(getString(R.string.gaze_title))
            .setContentText(getString(R.string.gaze_text))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.btn_gaze_stop),
                stop
            )
            .build()
    }

    override fun onDestroy() {
        running = false
        provider?.unbindAll()
        provider = null
        detector?.close()
        detector = null
        if (::analysisExecutor.isInitialized) analysisExecutor.shutdown()
        super.onDestroy()
    }

    companion object {
        @Volatile
        var running = false

        const val ACTION_STOP = "com.example.adapaneli.GAZE_STOP"

        private const val CHANNEL_ID = "gaze"
        private const val NOTIFICATION_ID = 7

        // Analiz aralığı: pil için seyrek. Tetikleme: bu kadar süre kesintisiz bakış.
        private const val ANALYSIS_INTERVAL_MS = 350L
        private const val HOLD_MS = 600L
        private const val GAP_MS = 250L
        private const val REARM_MS = 1_500L

        private const val EYE_OPEN_MIN = 0.6f
        private const val HEAD_ANGLE_MAX = 12f
    }
}
