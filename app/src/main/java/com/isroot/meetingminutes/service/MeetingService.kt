package com.isroot.meetingminutes.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.isroot.meetingminutes.MainActivity
import com.isroot.meetingminutes.engine.ModelChoice
import com.isroot.meetingminutes.engine.ModelManager
import com.isroot.meetingminutes.minutes.MinutesPrompts
import com.isroot.meetingminutes.pipeline.MeetingPipeline
import com.isroot.meetingminutes.session.MeetingSession
import com.isroot.meetingminutes.session.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

/**
 * 회의 녹음·전사를 화면이 꺼져도 계속하는 포그라운드 서비스.
 * 녹음 중에는 마이크 유형, 녹음이 끝나 남은 대기열을 처리할 때는 dataSync 유형으로 동작한다.
 */
class MeetingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_RECORDING -> { MeetingPipeline.requestStopRecording(); return START_NOT_STICKY }
            ACTION_CANCEL -> { cancelAll(); return START_NOT_STICKY }
        }
        val sessionId = intent?.getStringExtra(EXTRA_SESSION) ?: return START_NOT_STICKY
        if (job?.isActive == true) return START_NOT_STICKY
        val session = MeetingSession(File(MeetingPipeline.sessionsRoot(this), sessionId))
        val choice = runCatching { ModelChoice.valueOf(intent.getStringExtra(EXTRA_MODEL)!!) }.getOrDefault(ModelChoice.E2B)
        val mic = intent.action == ACTION_START_MIC

        createChannel()
        goForeground(mic, "준비 중…")
        acquireWakeLock()

        job = scope.launch {
            // 알림 갱신
            val notifier = launch {
                MeetingPipeline.live.map { describe(it) }.distinctUntilChanged().collectLatest { (text, recording) ->
                    goForeground(recording, text)
                }
            }
            try {
                if (intent.action == ACTION_IMPORT) {
                    val uri = Uri.parse(intent.getStringExtra(EXTRA_URI))
                    contentResolver.openInputStream(uri)!!.use { input ->
                        MeetingPipeline.inputFile(session).outputStream().use { input.copyTo(it) }
                    }
                }
                if (!mic) session.updateMeta { if (it.state == SessionState.RECORDING) it.copy(state = SessionState.PROCESSING) else it }
                MeetingPipeline.run(this@MeetingService, session, choice)
            } catch (_: Throwable) {
                // 상태는 MeetingPipeline.live / meta.json에 기록됨
            } finally {
                notifier.cancel()
                ModelManager.release() // 다음 회의까지 메모리 반환
                com.isroot.meetingminutes.engine.SpeechEngine.releaseRecognizer()
                releaseWakeLock()
                ServiceCompat.stopForeground(this@MeetingService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun cancelAll() {
        ModelManager.stopGeneration()
        job?.cancel()
    }

    private fun describe(s: com.isroot.meetingminutes.pipeline.LiveState): Pair<String, Boolean> {
        val head = if (s.recording) "녹음 중 ${MinutesPrompts.timestamp(s.inputMs)}" else s.step
        val tail = if (s.queued > 0) " · 전사 대기 ${s.queued}" else ""
        return (head + tail) to s.recording
    }

    private fun goForeground(mic: Boolean, text: String) {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("회의록 작성")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
        if (mic) {
            val stop = PendingIntent.getService(
                this, 1, Intent(this, MeetingService::class.java).setAction(ACTION_STOP_RECORDING), PendingIntent.FLAG_IMMUTABLE,
            )
            b.addAction(0, "녹음 종료", stop)
        }
        val n: Notification = b.build()
        val type = if (mic && Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        else if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, n, type)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "회의 녹음·전사", NotificationManager.IMPORTANCE_LOW))
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "meetingminutes:pipeline").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L) // 최대 6시간
        }
    }

    private fun releaseWakeLock() { wakeLock?.let { if (it.isHeld) it.release() }; wakeLock = null }

    override fun onDestroy() {
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "meeting"
        private const val NOTIFICATION_ID = 1
        const val ACTION_START_MIC = "start_mic"
        const val ACTION_IMPORT = "import"
        const val ACTION_RESUME = "resume"
        const val ACTION_STOP_RECORDING = "stop_recording"
        const val ACTION_CANCEL = "cancel"
        const val EXTRA_SESSION = "session"
        const val EXTRA_MODEL = "model"
        const val EXTRA_URI = "uri"

        fun start(ctx: Context, action: String, sessionId: String, model: ModelChoice, uri: Uri? = null) {
            val i = Intent(ctx, MeetingService::class.java).setAction(action)
                .putExtra(EXTRA_SESSION, sessionId).putExtra(EXTRA_MODEL, model.name)
            uri?.let { i.putExtra(EXTRA_URI, it.toString()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            ContextCompat.startForegroundService(ctx, i)
        }

        fun send(ctx: Context, action: String) {
            ctx.startService(Intent(ctx, MeetingService::class.java).setAction(action))
        }
    }
}
