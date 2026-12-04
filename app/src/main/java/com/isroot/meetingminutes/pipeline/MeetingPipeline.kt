package com.isroot.meetingminutes.pipeline

import android.content.Context
import android.net.Uri
import android.util.Log
import com.isroot.meetingminutes.audio.FileAudioDecoder
import com.isroot.meetingminutes.audio.MicRecorder
import com.isroot.meetingminutes.audio.WavFileWriter
import com.isroot.meetingminutes.engine.ModelChoice
import com.isroot.meetingminutes.engine.ModelManager
import com.isroot.meetingminutes.minutes.MinutesGenerator
import com.isroot.meetingminutes.minutes.MinutesPostProcess
import com.isroot.meetingminutes.minutes.MinutesPrompts
import com.isroot.meetingminutes.session.SessionMeta
import com.isroot.lmbridge.speech.Agglomerative
import com.isroot.lmbridge.speech.SpeechModels
import com.isroot.lmbridge.speech.SpeechRecognizer
import com.isroot.meetingminutes.audio.Wav
import com.isroot.meetingminutes.engine.SpeechEngine
import com.isroot.meetingminutes.segment.SpeechSegmenter
import com.isroot.meetingminutes.segment.UtteranceGrouper
import com.isroot.meetingminutes.session.MeetingSession
import com.isroot.meetingminutes.session.SessionSource
import com.isroot.meetingminutes.session.SessionState
import com.isroot.meetingminutes.session.TranscriptEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/** 화면·알림이 보는 진행 상태. */
data class LiveState(
    val sessionId: String? = null,
    /** 서비스가 이 세션을 처리 중인지 */
    val running: Boolean = false,
    val state: SessionState? = null,
    val recording: Boolean = false,
    /** 녹음(또는 파일 디코드)된 길이 */
    val inputMs: Long = 0,
    val inputProgress: Float? = null,
    val queued: Int = 0,
    /** 전사 완료된 오디오 길이 */
    val transcribedMs: Long = 0,
    /** 최근 구간의 처리 시간 ÷ 오디오 길이 (1보다 작으면 실시간보다 빠름) */
    val realtimeFactor: Double? = null,
    val speakers: Int = 0,
    val entries: List<TranscriptEntry> = emptyList(),
    val step: String = "",
    val minutes: String = "",
    val error: String? = null,
)

/**
 * 회의 1건의 처리 흐름.
 *
 * ```
 * 입력(마이크 or 파일) ─▶ VAD 발화 분할 ─▶ (화자 임베딩·실시간 화자 번호) ─▶ 발화 묶음 ─▶ queue/u_N.wav
 *                                                                                 │
 *   전사 워커: 대기열을 순서대로 ─▶ 전사(Whisper turbo, 4GB급은 SenseVoice · sherpa-onnx, LMBridge kmp-speech) ─▶ transcript.jsonl 기록 ─▶ 구간 파일 삭제
 *             └▶ (교정 켜짐) 다음 구간이 나오면 이전 구간을 앞뒤 문맥으로 교정, 6구간마다 용어집 갱신
 *                                                                                 │
 *   입력 종료 + 대기열 비움 ─▶ 화자 재군집(전체 기준) ─▶ 회의록 작성 ─▶ minutes.md
 * ```
 * 입력과 전사는 동시에 진행된다. 앱이 종료돼도 [MeetingSession]의 디스크 상태에서 이어서 처리한다.
 */
object MeetingPipeline {
    private const val TAG = "MeetingPipeline"
    private const val RATE = FileAudioDecoder.TARGET_RATE

    private val _live = MutableStateFlow(LiveState())
    val live: StateFlow<LiveState> = _live

    private val stopRecording = MutableStateFlow(false)

    fun requestStopRecording() { stopRecording.value = true }

    fun sessionsRoot(ctx: Context): File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "sessions").apply { mkdirs() }

    /** 세션을 끝까지 처리한다(신규·재개 공통). */
    suspend fun run(ctx: Context, session: MeetingSession, choice: ModelChoice) {
        stopRecording.value = false
        var meta = session.readMeta()
        _live.value = LiveState(sessionId = session.id, running = true, state = meta.state, entries = session.readTranscript().filter { it.text.isNotBlank() })
        try {
            if (meta.state != SessionState.WRITING) {
                // 전사 단계: Whisper만 올린다(Gemma는 교정을 켰을 때만 함께 올린다).
                step("음성 인식 모델 로딩 중…")
                val asr = SpeechEngine.acquireRecognizer(ctx)
                val reviser = if (meta.revise) {
                    step("교정용 Gemma 로딩 중…")
                    ModelManager.acquire(ctx, choice).let { (c, b) -> MinutesGenerator(c, b) }
                } else null
                val signal = Channel<Unit>(Channel.CONFLATED)
                coroutineScope {
                    if (!meta.inputDone) {
                        launch {
                            produce(ctx, session, signal)
                            session.updateMeta { it.copy(inputDone = true) }
                            _live.update { it.copy(recording = false, inputProgress = null) }
                            signal.trySend(Unit)
                        }
                    }
                    transcribeQueue(session, asr, reviser, signal)
                }
                SpeechEngine.releaseRecognizer() // 회의록 작성 전에 메모리 반환
                meta = session.updateMeta { it.copy(state = SessionState.WRITING) }
            }
            // 작성 단계: Gemma만 올린다.
            step("회의록 모델 로딩 중…")
            val (client, budget) = ModelManager.acquire(ctx, choice)
            finalize(session, MinutesGenerator(client, budget))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "session ${session.id} failed", e)
            val msg = e.message ?: e.javaClass.simpleName
            session.updateMeta { it.copy(error = msg) }
            _live.update { it.copy(error = msg, step = "실패 — 이어서 처리할 수 있습니다") }
            throw e
        } finally {
            SpeechEngine.releaseRecognizer()
            _live.update { it.copy(recording = false, running = false) }
        }
    }

    // ── 입력 → 대기열 ─────────────────────────────────────────────────────

    private suspend fun produce(ctx: Context, session: MeetingSession, signal: Channel<Unit>) {
        val meta = session.readMeta()
        // 재개: 마지막으로 대기열/전사에 들어간 지점 이후만 다시 분할한다.
        val doneUntilMs = maxOf(
            session.pendingUnits().maxOfOrNull { it.endMs } ?: 0L,
            session.readTranscript().maxOfOrNull { it.endMs } ?: 0L,
        )
        var index = session.nextIndex()
        SpeechSegmenter(
            vadModel = SpeechEngine.local(ctx, SpeechModels.SILERO_VAD) ?: error("VAD 모델이 없습니다"),
            speakerModel = if (meta.diarize) SpeechEngine.local(ctx, SpeechModels.CAMPPLUS_ZH_EN) ?: error("화자 임베딩 모델이 없습니다") else null,
        ).use { seg ->
            val base = doneUntilMs * RATE / 1000
            val grouper = UtteranceGrouper { unit ->
                session.enqueue(
                    index++, unit.samples,
                    (base + unit.startSample) * 1000 / RATE, (base + unit.endSample) * 1000 / RATE,
                    unit.speaker, unit.embedding,
                )
                _live.update { it.copy(queued = it.queued + 1, speakers = seg.speakerCount) }
                signal.trySend(Unit)
            }
            // 작게 녹음된 소리를 VAD·전사 전에 키운다(원본 full.wav에는 쓰지 않음). AutoGain 참고.
            val gain = com.isroot.meetingminutes.audio.AutoGain()
            fun feed(block: FloatArray, n: Int) {
                val loud = gain.process(block, n)
                seg.accept(loud, n) { grouper.add(it) }
                grouper.flushIfIdle(seg.totalSamples)
            }

            val liveRecording = meta.source == SessionSource.MIC && meta.state == SessionState.RECORDING
            if (liveRecording) {
                _live.update { it.copy(recording = true, state = SessionState.RECORDING) }
                step("녹음 중")
                WavFileWriter(session.fullAudio).use { wav ->
                    val offset = wav.durationMs
                    MicRecorder.stream().takeWhile { !stopRecording.value }.collect { block ->
                        wav.write(block, block.size)
                        feed(block, block.size)
                        _live.update { it.copy(inputMs = offset + seg.totalSamples * 1000 / RATE) }
                    }
                }
            } else {
                // 파일 세션, 또는 녹음 중 앱이 종료된 마이크 세션의 꼬리 부분
                val source = if (meta.source == SessionSource.MIC) {
                    WavFileWriter.repairHeader(session.fullAudio); session.fullAudio
                } else inputFile(session)
                step(if (meta.source == SessionSource.MIC) "녹음 파일 복구 중…" else "녹음 파일 분할 중…")
                var skip = base
                FileAudioDecoder.decode(ctx, Uri.fromFile(source), onSamples = { block, n ->
                    if (skip >= n) { skip -= n; return@decode }
                    val from = skip.toInt(); skip = 0
                    val part = if (from == 0) block else block.copyOfRange(from, n)
                    feed(part, part.size)
                    _live.update { it.copy(inputMs = doneUntilMs + seg.totalSamples * 1000 / RATE) }
                }, onProgress = { p -> _live.update { it.copy(inputProgress = p) } })
            }
            seg.flush { grouper.add(it) }
            grouper.flush()
            session.updateMeta { it.copy(durationMs = doneUntilMs + seg.totalSamples * 1000 / RATE, state = SessionState.PROCESSING) }
            _live.update { it.copy(state = SessionState.PROCESSING) }
        }
    }

    fun inputFile(session: MeetingSession): File = File(session.dir, "input.audio")

    // ── 대기열 → 전사 ─────────────────────────────────────────────────────

    private suspend fun transcribeQueue(
        session: MeetingSession,
        asr: SpeechRecognizer,
        reviser: MinutesGenerator?,
        signal: Channel<Unit>,
    ) {
        val meta = session.readMeta()
        val entries = session.readTranscript().toMutableList()
        val glossary = LinkedHashSet(initialGlossary(meta.meetingInfo))
        var sinceGlossary = 0
        _live.update { it.copy(queued = session.pendingUnits().size) }
        while (true) {
            val next = session.pendingUnits().firstOrNull()
            if (next == null) {
                if (session.readMeta().inputDone) break
                if (!_live.value.recording) step("다음 발화를 기다리는 중…")
                signal.receive()
                continue
            }
            step("전사 중 · 구간 ${next.index}")
            val t0 = System.nanoTime()
            val samples = Wav.readMono16(next.wav)
            // 0.6초 미만 구간은 Whisper가 "다음 영상" 같은 문장을 지어내기 쉬워 전사하지 않는다(맥 실측 2건).
            val text = if (samples.size < RATE * 6 / 10) "" else
                asr.transcribe(samples).let { if (MinutesPrompts.isAsrHallucination(it)) "" else it }
            val entry = TranscriptEntry(next.index, next.startMs, next.endMs, next.speaker, text, text, next.embedding)
            session.appendTranscript(entry) // 기록(fsync) 후에
            session.removeFromQueue(next)  // 구간 파일 삭제
            entries += entry

            // 교정: 방금 구간을 "뒤 문맥"으로 삼아 직전 구간을 다듬는다.
            val gen = reviser
            if (gen != null && text.isNotBlank()) {
                val spoken = entries.filter { it.text.isNotBlank() }
                if (spoken.size >= 2) {
                    val target = spoken[spoken.size - 2]
                    val before = spoken.getOrNull(spoken.size - 3)?.text.orEmpty()
                    step("교정 중 · 구간 ${target.index}")
                    val fixed = gen.revise(before, target.raw, text, glossary)
                    if (fixed != target.text) {
                        session.appendRevision(target.index, fixed)
                        entries[entries.indexOfFirst { it.index == target.index }] = target.copy(text = fixed, revised = true)
                    }
                }
                if (++sinceGlossary >= 6) {
                    sinceGlossary = 0
                    val recent = spoken.takeLast(6).joinToString("\n") { it.text }
                    runCatching { gen.extractGlossary(recent) }.getOrNull()?.let { terms ->
                        glossary += terms
                        while (glossary.size > 30) glossary.remove(glossary.first())
                    }
                }
            }
            val elapsed = (System.nanoTime() - t0) / 1e9
            val audioSec = (next.endMs - next.startMs) / 1000.0
            _live.update {
                it.copy(
                    queued = session.pendingUnits().size,
                    transcribedMs = next.endMs,
                    realtimeFactor = if (audioSec > 0) elapsed / audioSec else null,
                    entries = entries.filter { e -> e.text.isNotBlank() },
                )
            }
            Log.i(TAG, "unit ${next.index}: audio=%.1fs proc=%.1fs rtf=%.2f".format(audioSec, elapsed, elapsed / audioSec))
        }
    }

    /** "참석자: 김철수, 이영희" 같은 회의 정보에서 이름·용어 후보를 뽑는다. */
    fun initialGlossary(info: String): List<String> =
        info.lines().flatMap { line -> line.substringAfter(':').split(',', '·', '/') }
            .map { it.trim() }.filter { it.length in 2..20 && !it.any(Char::isDigit) }.distinct().take(20)

    /**
     * 앱이 이미 아는 회의록 칸. LLM에 맡기지 않고 양식에 미리 채우며, 생성 후에도 표의 이 칸을 이 값으로 되돌린다.
     * 일시: 녹음 세션은 녹음 시작 시각, 가져온 파일은 파일 이름의 날짜(예: 261119_…). 모르면 넣지 않는다.
     */
    fun knownFields(meta: SessionMeta, speakers: Int): MinutesPostProcess.KnownFields {
        val fromInfo = meta.meetingInfo.lines().mapNotNull { l ->
            val k = l.substringBefore(':', "").trim(); val v = l.substringAfter(':', "").trim()
            if (k.isNotEmpty() && v.isNotEmpty()) k to v else null
        }.toMap()
        val date = when (meta.source) {
            SessionSource.MIC -> java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.KOREA).format(java.util.Date(meta.createdAt))
            SessionSource.FILE -> MinutesPostProcess.dateFromFileName(meta.audioName)
        }
        val values = LinkedHashMap<String, String>()
        fromInfo["회의명"]?.let { values["회의명"] = it }
        (fromInfo["일시"] ?: date)?.let { values["일시"] = it }
        fromInfo["장소"]?.let { values["장소"] = it }
        (fromInfo["참석자"] ?: if (meta.diarize && speakers > 0) (1..speakers).joinToString(", ") { "화자$it" } + " (목소리로 구분)" else null)
            ?.let { values["참석자"] = it }
        values["녹음 길이"] = MinutesPrompts.timestamp(meta.durationMs)
        return MinutesPostProcess.KnownFields(values)
    }

    /** "참석자: 김철수, 이영희, 박민수" → 3. 없으면 null. */
    fun attendeeCount(info: String): Int? =
        info.lines().firstOrNull { it.trim().startsWith("참석자") }
            ?.substringAfter(':')?.split(',', '·', '/', '、')?.count { it.isNotBlank() }?.takeIf { it > 0 }

    // ── 마무리: 화자 재군집 → 회의록 ───────────────────────────────────────

    /** 전체 발언의 화자 임베딩을 다시 묶어 최종 라벨을 정하고, 화면용 녹취록 텍스트를 만든다. */
    fun buildTranscript(entries: List<TranscriptEntry>, diarize: Boolean, maxSpeakers: Int? = null): Pair<String, Int> {
        val spoken = entries.filter { it.text.isNotBlank() }
        if (!diarize) return spoken.joinToString("\n") { "[${MinutesPrompts.timestamp(it.startMs)}] ${it.text}" } to 0
        val labels = Agglomerative.cluster(
            spoken.map { it.embedding },
            threshold = 0.5f,
            weights = spoken.map { (it.endMs - it.startMs) / 1000.0 },
            maxClusters = maxSpeakers,
        )
        var last = -1
        val lines = spoken.mapIndexed { i, e ->
            val l = if (labels[i] >= 0) labels[i] else last // 임베딩 없는 짧은 발화는 직전 화자로
            last = l
            val who = if (l >= 0) "화자${l + 1}" else "화자?"
            "[${MinutesPrompts.timestamp(e.startMs)}] $who: ${e.text}"
        }
        return lines.joinToString("\n") to (labels.maxOrNull()?.plus(1) ?: 0)
    }

    private suspend fun finalize(session: MeetingSession, gen: MinutesGenerator) {
        val meta = session.readMeta()
        val (transcript, speakers) = buildTranscript(session.readTranscript(), meta.diarize, attendeeCount(meta.meetingInfo))
        session.transcriptMd.writeText(transcript)
        if (transcript.isBlank()) {
            // 말소리가 없던 녹음: 오류로 남기면 "이어서"를 눌러도 같은 오류가 반복되므로 완료로 닫는다.
            val note = "# 회의록\n\n녹음(${MinutesPrompts.timestamp(meta.durationMs)})에서 말소리를 찾지 못했습니다.\n"
            session.minutesFile.writeText(note)
            session.updateMeta { it.copy(state = SessionState.DONE, error = null) }
            _live.update { it.copy(state = SessionState.DONE, minutes = note, step = "말소리가 감지되지 않았습니다") }
            return
        }
        _live.update { it.copy(state = SessionState.WRITING, speakers = speakers, queued = 0) }
        step("회의록 작성 중…")
        val known = knownFields(meta, speakers)
        val info = buildString {
            known.values.forEach { (k, v) -> append("$k: $v\n") }
            append("녹음: ${meta.audioName}\n")
            if (meta.meetingInfo.isNotBlank()) append(meta.meetingInfo.trim())
        }
        val labels = (1..speakers).map { "화자$it" }
        val raw = gen.writeMinutes(
            transcript, MinutesPostProcess.prefillTemplate(meta.template, known), info, meta.diarize, labels,
            onCondense = { d, t -> step("녹취 요약 중… ($d/$t)") },
            onToken = { s -> _live.update { it.copy(minutes = s) } },
            onStep = { step(it) },
        )
        val minutes = MinutesPostProcess.process(raw, known, speakers)
        session.minutesFile.writeText(minutes)
        session.updateMeta { it.copy(state = SessionState.DONE, error = null) }
        _live.update { it.copy(state = SessionState.DONE, minutes = minutes, step = "완료") }
    }

    private fun step(s: String) = _live.update { it.copy(step = s) }

    fun clearLive() { _live.value = LiveState() }
}
