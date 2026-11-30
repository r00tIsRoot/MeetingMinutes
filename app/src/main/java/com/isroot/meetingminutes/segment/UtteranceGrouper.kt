package com.isroot.meetingminutes.segment

import com.isroot.lmbridge.speech.Embeddings

/** VAD가 잘라낸 발화 구간 하나. 샘플은 16kHz mono float. */
class SpeechPiece(
    val startSample: Long,
    val samples: FloatArray,
    /** 화자 번호(실시간 배정). 너무 짧아 임베딩을 못 구했으면 null. */
    val speaker: Int?,
    val embedding: FloatArray?,
) {
    val endSample: Long get() = startSample + samples.size
}

/** 전사 1회 분량(같은 화자의 연속 발화 묶음). */
class TranscriptionUnit(
    val startSample: Long,
    val endSample: Long,
    val samples: FloatArray,
    val speaker: Int?,
    /** 구성 발화 임베딩의 평균(정규화). 회의 종료 후 재군집에 쓴다. */
    val embedding: FloatArray?,
)

/**
 * 발화 구간을 전사 단위로 묶는다(순수 로직).
 *
 * - 화자가 바뀌면 끊는다(화자를 모르는 짧은 발화는 현재 묶음에 붙인다).
 * - 묶음 길이가 [maxSeconds]를 넘으면 끊는다(Gemma 오디오 1회 입력 상한 약 30초).
 * - 발화 사이 간격이 [maxGapSeconds]보다 길면 끊는다(주제·발언이 바뀌었을 가능성).
 * - 발화와 발화 사이에는 짧은 무음([joinSilenceSeconds])을 넣어 이어 붙인다.
 * - 회의 중에는 [flushIfIdle]로 일정 시간 말이 없으면 묶음을 내보내 바로 전사되게 한다.
 */
class UtteranceGrouper(
    private val sampleRate: Int = 16_000,
    private val maxSeconds: Float = 25f,
    private val maxGapSeconds: Float = 3f,
    private val joinSilenceSeconds: Float = 0.3f,
    private val emit: (TranscriptionUnit) -> Unit,
) {
    private val pieces = mutableListOf<SpeechPiece>()
    private var speaker: Int? = null

    private fun lengthSamples(extra: SpeechPiece? = null): Long {
        val all = if (extra != null) pieces + extra else pieces
        if (all.isEmpty()) return 0
        val join = (joinSilenceSeconds * sampleRate).toLong()
        return all.sumOf { it.samples.size.toLong() } + join * (all.size - 1)
    }

    fun add(piece: SpeechPiece) {
        if (pieces.isNotEmpty()) {
            val gap = (piece.startSample - pieces.last().endSample).toFloat() / sampleRate
            val speakerChanged = piece.speaker != null && speaker != null && piece.speaker != speaker
            val tooLong = lengthSamples(piece) > (maxSeconds * sampleRate).toLong()
            if (speakerChanged || tooLong || gap > maxGapSeconds) flush()
        }
        pieces += piece
        if (speaker == null) speaker = piece.speaker
    }

    /** 마지막 발화 끝에서 [idleSeconds] 이상 지났으면 묶음을 내보낸다. */
    fun flushIfIdle(nowSample: Long, idleSeconds: Float = 2f) {
        if (pieces.isNotEmpty() && (nowSample - pieces.last().endSample) > (idleSeconds * sampleRate).toLong()) flush()
    }

    fun flush() {
        if (pieces.isEmpty()) return
        val join = (joinSilenceSeconds * sampleRate).toInt()
        val out = FloatArray(lengthSamples().toInt())
        var off = 0
        pieces.forEachIndexed { i, p ->
            if (i > 0) off += join
            p.samples.copyInto(out, off)
            off += p.samples.size
        }
        val embs = pieces.mapNotNull { it.embedding }
        emit(
            TranscriptionUnit(
                startSample = pieces.first().startSample,
                endSample = pieces.last().endSample,
                samples = out,
                speaker = speaker,
                embedding = if (embs.isEmpty()) null else Embeddings.mean(embs),
            ),
        )
        pieces.clear()
        speaker = null
    }
}
