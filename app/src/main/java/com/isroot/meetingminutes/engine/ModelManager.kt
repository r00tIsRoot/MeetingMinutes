package com.isroot.meetingminutes.engine

import android.app.ActivityManager
import android.content.Context
import com.isroot.lmbridge.LMBridge
import com.isroot.lmbridge.LMBridgeClient
import com.isroot.lmbridge.download.ModelDownloadManager
import com.isroot.lmbridge.models.LMBridgeError
import com.isroot.lmbridge.models.ModelCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

enum class ModelChoice(val info: ModelDownloadManager.ModelInfo, val label: String) {
    E2B(ModelCatalog.GEMMA_4_E2B_IT, "Gemma 4 E2B (2.6GB)"),
    E4B(ModelCatalog.GEMMA_4_E4B_IT, "Gemma 4 E4B (3.7GB)");

    companion object {
        /** 기본 권장: 8GB 초과 → E4B(회의록 작성 최대 PSS 약 7GB), 그 이하 → E2B(약 4GB). S948N 실측. */
        fun recommendedFor(totalMemBytes: Long): ModelChoice =
            if (totalMemBytes > 8L * 1024 * 1024 * 1024) E4B else E2B
    }
}

/** 실기기 측정용 강제 설정(디버그 빌드에서 인텐트 extra로만 바꾼다). null이면 앱 정책대로. */
object EngineOverrides {
    @Volatile var maxTokens: Int? = null
    @Volatile var backend: LMBridge.Backend? = null
}

/** 앱 전체에서 하나의 엔진을 공유한다(UI와 포그라운드 서비스가 함께 쓴다). */
object ModelManager {
    sealed interface Phase {
        data object Idle : Phase
        data object Loading : Phase
        data class Ready(val backend: LMBridge.Backend, val maxTokens: Int) : Phase
        data class Failed(val message: String) : Phase
    }

    private val mutex = Mutex()
    private var client: LMBridgeClient? = null
    private var budget: Budget? = null
    private var loadedChoice: ModelChoice? = null

    private val _phase = MutableStateFlow<Phase>(Phase.Idle)
    val phase: StateFlow<Phase> = _phase

    fun totalMem(ctx: Context): Long {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem
    }

    /** adb push로 넣은 모델 파일(앱 외부 files 디렉터리)이 있으면 다운로드 없이 그 파일을 쓴다. */
    fun sideloaded(ctx: Context, choice: ModelChoice): File? =
        ctx.getExternalFilesDir(null)?.let { File(it, choice.info.modelFile) }?.takeIf { it.isFile && it.length() > 0 }

    /** 다운로드 전용(initialize 하지 않음 → 네이티브 자원 미점유). */
    fun downloader(ctx: Context, choice: ModelChoice): ModelDownloadManager =
        LMBridgeClient.Builder(ctx).setModel(choice.info).build().models

    fun isAvailable(ctx: Context, choice: ModelChoice) =
        sideloaded(ctx, choice) != null || downloader(ctx, choice).isModelDownloaded(choice.info)

    /**
     * 모델을 로드한다(이미 로드돼 있으면 그대로). GPU 우선, GPU를 못 쓰면 CPU(앱 정책).
     * 큰 KV로 초기화가 실패하면 한 단계 작은 KV로 한 번 더 시도한다.
     */
    suspend fun acquire(ctx: Context, choice: ModelChoice): Pair<LMBridgeClient, Budget> = mutex.withLock {
        val c = client
        if (c != null && loadedChoice == choice) return c to budget!!
        releaseLocked()
        _phase.value = Phase.Loading
        val device = Budget.forDevice(totalMem(ctx))
        // 앱 정책 예산 → 실패하면 KV를 절반으로 한 번 더(4,096 미만으로는 내리지 않음)
        val tiers = EngineOverrides.maxTokens?.let { listOf(Budget.forMaxTokens(it, device.gpuFp32)) }
            ?: listOf(device, Budget.forMaxTokens(device.maxNumTokens / 2, device.gpuFp32, minOf(device.directLimitChars, Budget.MAX_DIRECT_CHARS)))
                .filter { it.maxNumTokens >= 4096 }.distinctBy { it.maxNumTokens }
        var last: Throwable? = null
        for (tier in tiers) {
            val tokens = tier.maxNumTokens
            for (backend in EngineOverrides.backend?.let { listOf(it) } ?: listOf(LMBridge.Backend.GPU, LMBridge.Backend.CPU)) {
                val b = LMBridgeClient.Builder(ctx)
                    .setBackend(backend)
                    .setMaxNumTokens(tokens)
                    .setCpuThreadCount(Runtime.getRuntime().availableProcessors().coerceIn(2, 6))
                    // GPU 기본 정밀도(FP16)는 긴 입력(약 4,000자 이상)에서 출력이 깨졌다(날짜 "200000-11-19", "릿릿릿" 등).
                    // FP32로 올리면 같은 입력이 정확했다(맥 GPU, E2B·E4B 실측). CPU는 원래 정확해서 건드리지 않는다.
                    .let { if (backend == LMBridge.Backend.GPU && tier.gpuFp32) it.setActivationPrecision(LMBridge.ActivationPrecision.FLOAT32) else it }
                sideloaded(ctx, choice)?.let { b.setModelPath(it.absolutePath) } ?: b.setModel(choice.info)
                val nc = b.build()
                try {
                    nc.initialize()
                    client = nc
                    budget = tier
                    loadedChoice = choice
                    _phase.value = Phase.Ready(backend, tokens)
                    return nc to budget!!
                } catch (e: LMBridgeError.BackendUnavailable) {
                    last = e
                    withContext(Dispatchers.Default) { runCatching { nc.release() } }
                } catch (e: LMBridgeError.ModelNotFound) {
                    withContext(Dispatchers.Default) { runCatching { nc.release() } }
                    _phase.value = Phase.Failed("모델 파일이 없습니다. 먼저 다운로드하세요.")
                    throw e
                } catch (e: Throwable) {
                    last = e
                    withContext(Dispatchers.Default) { runCatching { nc.release() } }
                    break // 다음(작은) KV 단계로
                }
            }
        }
        _phase.value = Phase.Failed(last?.message ?: "모델 로드 실패")
        throw last ?: IllegalStateException("모델 로드 실패")
    }

    fun stopGeneration() { client?.stop() }

    suspend fun release() = mutex.withLock { releaseLocked() }

    private suspend fun releaseLocked() {
        val c = client ?: return
        client = null
        loadedChoice = null
        withContext(Dispatchers.Default) { runCatching { c.release() } }
        _phase.value = Phase.Idle
    }
}
