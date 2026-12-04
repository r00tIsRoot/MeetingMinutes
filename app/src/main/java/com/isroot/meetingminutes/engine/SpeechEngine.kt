package com.isroot.meetingminutes.engine

import android.app.ActivityManager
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
 * - 전사 모델은 기기 메모리로 고른다([recognizerFor]).
 *   - 일반 기기: Whisper large-v3-turbo(1,036MB). 실제 회의 22분 CER 23.3%(S948N, 음량 보정, 기존 도구 대화기록 기준).
 *   - 4GB급 기기: SenseVoice Small(239MB). 같은 회의 CER 25.5%(SM-A426N), 받아쓰기 172초, 최대 PSS 1.28GB.
 *     SM-A426N(4GB)은 Whisper turbo를 불러오다 메모리 부족으로 종료됐다(여유 약 900MB).
 * - Gemma는 회의록 작성에만 쓴다(오디오 입력 안 씀). 전사 중에는 Whisper만, 작성할 때는 Gemma만 올린다.
 */
object SpeechEngine {
    /** 전체 메모리가 이 값 이하이면(4GB급 기기, 보고값 약 3.5GiB) 가벼운 SenseVoice를 쓴다. */
    private const val LOW_MEMORY_BYTES = 5L * 1024 * 1024 * 1024

    fun recognizerFor(totalMemBytes: Long): SpeechModel =
        if (totalMemBytes <= LOW_MEMORY_BYTES) SpeechModels.SENSE_VOICE_SMALL else SpeechModels.WHISPER_TURBO

    fun recognizer(ctx: Context): SpeechModel = recognizerFor(totalMemBytes(ctx))

    fun required(ctx: Context): List<SpeechModel> = listOf(recognizer(ctx), SpeechModels.SILERO_VAD, SpeechModels.CAMPPLUS_ZH_EN)

    /** 설정 화면 표시용 이름 */
    fun recognizerName(ctx: Context): String =
        if (recognizer(ctx) == SpeechModels.SENSE_VOICE_SMALL) "SenseVoice Small (저사양 기기용)" else "Whisper turbo"

    private fun totalMemBytes(ctx: Context): Long {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return ActivityManager.MemoryInfo().also(am::getMemoryInfo).totalMem
    }

    private val mutex = Mutex()
    private var recognizer: SpeechRecognizer? = null

    fun manager(ctx: Context) = SpeechModelManager(ctx)

    /** adb push로 넣은 폴더(외부 files/speech/<HF 저장소 이름>)가 있으면 다운로드 없이 쓴다(검증용). */
    fun local(ctx: Context, model: SpeechModel): LocalSpeechModel? {
        manager(ctx).local(model)?.let { return it }
        val dir = ctx.getExternalFilesDir("speech")?.resolve(model.repo.substringAfterLast('/')) ?: return null
        return runCatching { LocalSpeechModel.fromDirectory(model, dir.path) }.getOrNull()
    }

    fun missing(ctx: Context): List<SpeechModel> = required(ctx).filter { local(ctx, it) == null }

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
            local(ctx, recognizer(ctx)) ?: error("음성 인식 모델이 없습니다. 먼저 다운로드하세요."),
            RecognizerOptions(language = "ko", numThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)),
        ).also { recognizer = it }
    }

    suspend fun releaseRecognizer() = mutex.withLock {
        recognizer?.release()
        recognizer = null
    }
}
