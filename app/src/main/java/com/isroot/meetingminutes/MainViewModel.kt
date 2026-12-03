package com.isroot.meetingminutes

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.isroot.lmbridge.LMBridge
import com.isroot.lmbridge.download.ModelDownloadManager.DownloadStatus
import com.isroot.meetingminutes.engine.ModelChoice
import com.isroot.meetingminutes.engine.ModelManager
import com.isroot.meetingminutes.engine.SpeechEngine
import com.isroot.meetingminutes.pipeline.MeetingPipeline
import com.isroot.meetingminutes.service.MeetingService
import com.isroot.meetingminutes.session.MeetingSession
import com.isroot.meetingminutes.session.SessionMeta
import com.isroot.meetingminutes.session.SessionSource
import com.isroot.meetingminutes.session.SessionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface ModelPhase {
    data object NotDownloaded : ModelPhase
    data class Downloading(val percent: Int, val note: String) : ModelPhase
    data object Available : ModelPhase
    data class Failed(val message: String) : ModelPhase
}

data class SessionSummary(
    val id: String,
    val title: String,
    val state: SessionState,
    val pending: Int,
    val error: String?,
    /** 화면 표시용: 시작 시각(ms), 길이(ms), 녹음/가져온 파일 여부, 원본 이름 */
    val createdAt: Long = 0,
    val durationMs: Long = 0,
    val source: SessionSource = SessionSource.MIC,
    val audioName: String = "",
)

data class UiState(
    val modelChoice: ModelChoice = ModelChoice.E2B,
    val modelPhase: ModelPhase = ModelPhase.NotDownloaded,
    val hfToken: String = "",
    val template: String = "",
    val meetingInfo: String = "",
    val diarize: Boolean = true,
    val revise: Boolean = false,
    /** 화면에 열어 둔 세션(진행 중이거나 지난 회의) */
    val openSessionId: String? = null,
    val openMinutes: String = "",
    val openTranscript: String = "",
    val sessions: List<SessionSummary> = emptyList(),
    val savedPath: String? = null,
    val error: String? = null,
    /** 아직 없는 음성 모델(Whisper·VAD·화자 임베딩) 크기. 0이면 준비됨. */
    val speechMissingBytes: Long = 0,
    val speechDownload: ModelPhase? = null,
) {
    val ready: Boolean get() = modelPhase is ModelPhase.Available && speechMissingBytes == 0L
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx: Context get() = getApplication()
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val defaultTemplate: String =
        app.assets.open("template_default.md").bufferedReader().use { it.readText() }
    private val root = MeetingPipeline.sessionsRoot(app)

    private val _state = MutableStateFlow(
        UiState(
            modelChoice = runCatching { ModelChoice.valueOf(prefs.getString(KEY_MODEL, null)!!) }
                .getOrDefault(ModelChoice.recommendedFor(ModelManager.totalMem(app))),
            hfToken = prefs.getString(KEY_TOKEN, "") ?: "",
            template = prefs.getString(KEY_TEMPLATE, null) ?: defaultTemplate,
            diarize = prefs.getBoolean(KEY_DIARIZE, true),
            revise = prefs.getBoolean(KEY_REVISE, false),
        ),
    )
    val state: StateFlow<UiState> = _state
    val live = MeetingPipeline.live
    val engine = ModelManager.phase

    init {
        if (BuildConfig.DEBUG) LMBridge.logLevel = LMBridge.LogLevel.DEBUG
        refreshModel()
        refreshSessions()
        // 진행 중이던 세션이 끝나면 목록·결과를 갱신
        viewModelScope.launch {
            var last: SessionState? = null
            var wasRunning = false
            live.collect { l ->
                if (l.state != last || l.running != wasRunning) { last = l.state; wasRunning = l.running; refreshSessions() }
            }
        }
    }

    // ── 모델 ────────────────────────────────────────────────────────────────

    private fun refreshModel() {
        val c = _state.value.modelChoice
        _state.update {
            it.copy(
                modelPhase = if (ModelManager.isAvailable(ctx, c)) ModelPhase.Available else ModelPhase.NotDownloaded,
                speechMissingBytes = SpeechEngine.totalBytes(SpeechEngine.missing(ctx)),
            )
        }
    }

    /** 음성 모델(공개 저장소, 토큰 불필요)을 받는다. */
    fun downloadSpeechModels() {
        viewModelScope.launch {
            SpeechEngine.downloadMissing(ctx).collect { st ->
                _state.update {
                    it.copy(speechDownload = when (st) {
                        is DownloadStatus.Downloading -> ModelPhase.Downloading(st.progressPercent, "${st.receivedBytes / 1_000_000}/${st.totalBytes / 1_000_000}MB")
                        is DownloadStatus.Verifying -> ModelPhase.Downloading(100, "무결성 검증 중…")
                        is DownloadStatus.Failed -> ModelPhase.Failed("음성 모델 다운로드 실패: ${st.message}")
                        is DownloadStatus.Completed -> null
                        else -> it.speechDownload
                    })
                }
            }
            refreshModel()
        }
    }

    fun selectModel(choice: ModelChoice) {
        if (isBusy()) return
        prefs.edit().putString(KEY_MODEL, choice.name).apply()
        _state.update { it.copy(modelChoice = choice) }
        refreshModel()
    }

    fun setToken(token: String) {
        prefs.edit().putString(KEY_TOKEN, token.trim()).apply()
        _state.update { it.copy(hfToken = token) }
    }

    fun downloadModel() {
        val c = _state.value.modelChoice
        viewModelScope.launch {
            ModelManager.downloader(ctx, c).downloadModel(c.info, _state.value.hfToken.trim().ifEmpty { null }).collect { st ->
                _state.update {
                    it.copy(modelPhase = when (st) {
                        is DownloadStatus.NotStarted -> ModelPhase.Downloading(0, "시작 대기…")
                        is DownloadStatus.Downloading -> ModelPhase.Downloading(st.progressPercent, "${st.receivedBytes / 1_000_000}/${st.totalBytes / 1_000_000}MB")
                        is DownloadStatus.Verifying -> ModelPhase.Downloading(100, "무결성 검증 중…")
                        is DownloadStatus.Completed -> ModelPhase.Available
                        is DownloadStatus.Failed -> ModelPhase.Failed(
                            "다운로드 실패: ${st.message}" +
                                if (st.message.contains("401") || st.message.contains("403")) "\nHuggingFace에서 Gemma 라이선스 동의 후 읽기 토큰을 입력하세요." else "",
                        )
                    })
                }
            }
        }
    }

    // ── 설정 ────────────────────────────────────────────────────────────────

    fun setTemplate(text: String) { prefs.edit().putString(KEY_TEMPLATE, text).apply(); _state.update { it.copy(template = text) } }
    fun resetTemplate() = setTemplate(defaultTemplate)
    fun importTemplate(uri: Uri) {
        runCatching { ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() } }
            .onSuccess(::setTemplate)
            .onFailure { e -> _state.update { it.copy(error = "양식 파일을 읽지 못했습니다: ${e.message}") } }
    }
    fun setMeetingInfo(text: String) = _state.update { it.copy(meetingInfo = text) }
    fun setDiarize(on: Boolean) { prefs.edit().putBoolean(KEY_DIARIZE, on).apply(); _state.update { it.copy(diarize = on) } }
    fun setRevise(on: Boolean) { prefs.edit().putBoolean(KEY_REVISE, on).apply(); _state.update { it.copy(revise = on) } }

    // ── 회의 시작 · 제어 ─────────────────────────────────────────────────────

    fun isBusy(): Boolean = live.value.running

    private fun newSession(source: SessionSource, audioName: String): MeetingSession {
        val s = _state.value
        val id = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.KOREA).format(Date())
        return MeetingSession.create(
            root,
            SessionMeta(
                id = id, createdAt = System.currentTimeMillis(), source = source, audioName = audioName,
                meetingInfo = s.meetingInfo, template = s.template, diarize = s.diarize, revise = s.revise,
                state = if (source == SessionSource.MIC) SessionState.RECORDING else SessionState.PROCESSING,
                inputDone = false, durationMs = 0,
            ),
        )
    }

    fun startRecording() {
        if (isBusy()) return
        val session = newSession(SessionSource.MIC, "회의 녹음")
        open(session.id)
        MeetingService.start(ctx, MeetingService.ACTION_START_MIC, session.id, _state.value.modelChoice)
    }

    fun stopRecording() = MeetingService.send(ctx, MeetingService.ACTION_STOP_RECORDING)

    fun cancel() = MeetingService.send(ctx, MeetingService.ACTION_CANCEL)

    fun importAudio(uri: Uri) {
        if (isBusy()) return
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: uri.lastPathSegment ?: "녹음 파일"
        val session = newSession(SessionSource.FILE, name)
        open(session.id)
        MeetingService.start(ctx, MeetingService.ACTION_IMPORT, session.id, _state.value.modelChoice, uri)
    }

    fun resume(id: String) {
        if (isBusy()) return
        open(id)
        MeetingService.start(ctx, MeetingService.ACTION_RESUME, id, _state.value.modelChoice)
    }

    /** 전사는 그대로 두고 화자 정리·회의록 작성만 다시 한다(양식을 바꿨을 때 등). */
    fun rewriteMinutes(id: String) {
        if (isBusy()) return
        // 없는 세션이면 무시한다(MeetingSession 생성이 빈 폴더를 만들기 때문에 먼저 확인)
        if (!java.io.File(root, "$id/meta.json").isFile) return
        val s = MeetingSession(java.io.File(root, id))
        val cur = _state.value
        s.updateMeta { it.copy(state = SessionState.WRITING, template = cur.template, meetingInfo = cur.meetingInfo.ifBlank { it.meetingInfo }) }
        resume(id)
    }

    // ── 지난 회의 ───────────────────────────────────────────────────────────

    fun refreshSessions() {
        viewModelScope.launch(Dispatchers.IO) {
            val list = MeetingSession.list(root).mapNotNull { s ->
                val m = runCatching { s.readMeta() }.getOrNull() ?: return@mapNotNull null
                SessionSummary(
                    s.id, "${s.id.take(8)} ${s.id.drop(9).take(4).chunked(2).joinToString(":")} · ${m.audioName}", m.state, s.pendingUnits().size, m.error,
                    createdAt = m.createdAt, durationMs = m.durationMs, source = m.source, audioName = m.audioName,
                )
            }
            _state.update { it.copy(sessions = list) }
            _state.value.openSessionId?.let { loadOpen(it) }
        }
    }

    fun open(id: String?) {
        _state.update { it.copy(openSessionId = id, openMinutes = "", openTranscript = "", savedPath = null) }
        if (id != null) viewModelScope.launch(Dispatchers.IO) { loadOpen(id) }
    }

    private fun loadOpen(id: String) {
        val s = MeetingSession(java.io.File(root, id))
        val minutes = if (s.minutesFile.isFile) s.minutesFile.readText() else ""
        val transcript = if (s.transcriptMd.isFile) s.transcriptMd.readText()
        else MeetingPipeline.buildTranscript(s.readTranscript(), diarize = false).first
        _state.update { if (it.openSessionId == id) it.copy(openMinutes = minutes, openTranscript = transcript) else it }
    }

    fun setMinutes(text: String) {
        _state.update { it.copy(openMinutes = text) }
        _state.value.openSessionId?.let { MeetingSession(java.io.File(root, it)).minutesFile.writeText(text) }
    }

    fun suggestedFileName(): String = "회의록_${_state.value.openSessionId ?: "new"}.md"

    fun exportTo(uri: Uri) {
        runCatching { ctx.contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter().use { it.write(_state.value.openMinutes) } }
            .onSuccess { _state.update { it.copy(savedPath = uri.toString()) } }
            .onFailure { e -> _state.update { it.copy(error = "저장 실패: ${e.message}") } }
    }

    fun clearError() = _state.update { it.copy(error = null) }

    private companion object {
        const val KEY_MODEL = "model"
        const val KEY_TOKEN = "hf_token"
        const val KEY_TEMPLATE = "template"
        const val KEY_DIARIZE = "diarize"
        const val KEY_REVISE = "revise"
    }
}
