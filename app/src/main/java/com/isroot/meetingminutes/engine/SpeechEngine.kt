package com.isroot.meetingminutes.engine

import android.content.Context
import com.isroot.lmbridge.download.ModelDownloadManager.DownloadStatus
import com.isroot.lmbridge.speech.LocalSpeechModel
import com.isroot.lmbridge.speech.RecognizerOptions
import com.isroot.lmbridge.speech.SpeechModel
import com.isroot.lmbridge.speech.SpeechModelManager
import com.isroot.lmbridge.speech.SpeechModels
import com.isroot.lmbridge.speech.SpeechRecognizer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 음성 모델(전사·VAD·화자 임베딩) 관리. 앱 정책:
 * - 전사는 Whisper large-v3-turbo. 실제 회의 41분 실측(맥, 같은 구간)에서 Qwen3-ASR 0.6B CER 44.2% → 36.2%,
 *   처리 속도 x0.26. (기준 녹취가 Whisper 계열이라 점수가 유리하게 나왔을 수 있음)
 * - Gemma는 회의록 작성에만 쓴다(오디오 입력 안 씀). 전사 중에는 Whisper만, 작성할 때는 Gemma만 올린다.
 */
object SpeechEngine {
    val RECOGNIZER: SpeechModel = SpeechModels.WHISPER_TURBO
    val REQUIRED: List<SpeechModel> = listOf(RECOGNIZER, SpeechModels.SILERO_VAD, SpeechModels.CAMPPLUS_ZH_EN)

    private val mutex = Mutex()
    private var recognizer: SpeechRecognizer? = null

    fun manager(ctx: Context) = SpeechModelManager(ctx)

    /** adb push로 넣은 폴더(외부 files/speech/<HF 저장소 이름>)가 있으면 다운로드 없이 쓴다(검증용). */
    fun local(ctx: Context, model: SpeechModel): LocalSpeechModel? {
        manager(ctx).local(model)?.let { return it }
        val dir = ctx.getExternalFilesDir("speech")?.resolve(model.repo.substringAfterLast('/')) ?: return null
        return runCatching { LocalSpeechModel.fromDirectory(model, dir.path) }.getOrNull()
    }

    fun missing(ctx: Context): List<SpeechModel> = REQUIRED.filter { local(ctx, it) == null }

    fun totalBytes(models: List<SpeechModel>) = models.sumOf { it.sizeInBytes }

    /** 빠진 음성 모델을 차례로 받는다(토큰 불필요). 진행률은 남은 모델 전체 기준. */
    fun downloadMissing(ctx: Context): Flow<DownloadStatus> = flow {
        val todo = missing(ctx)
        val total = totalBytes(todo).coerceAtLeast(1)
        var done = 0L
        for (m in todo) {
            var failed: DownloadStatus.Failed? = null
            manager(ctx).download(m).collect { st ->
                when (st) {
                    is DownloadStatus.Downloading -> {
                        val r = done + st.receivedBytes
                        emit(DownloadStatus.Downloading(total, r, (r * 100 / total).toInt()))
                    }
                    is DownloadStatus.Failed -> failed = st
                    else -> Unit
                }
            }
            failed?.let { emit(it); return@flow }
            done += m.sizeInBytes
        }
        emit(DownloadStatus.Completed(""))
    }

    suspend fun acquireRecognizer(ctx: Context): SpeechRecognizer = mutex.withLock {
        recognizer ?: SpeechRecognizer.create(
            local(ctx, RECOGNIZER) ?: error("음성 인식 모델이 없습니다. 먼저 다운로드하세요."),
            RecognizerOptions(language = "ko", numThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)),
        ).also { recognizer = it }
    }

    suspend fun releaseRecognizer() = mutex.withLock {
        recognizer?.release()
        recognizer = null
    }
}
