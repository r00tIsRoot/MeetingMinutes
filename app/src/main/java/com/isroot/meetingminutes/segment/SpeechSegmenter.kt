package com.isroot.meetingminutes.segment

import com.isroot.lmbridge.speech.LocalSpeechModel
import com.isroot.lmbridge.speech.OnlineSpeakerClusterer
import com.isroot.lmbridge.speech.SpeakerEmbedder
import com.isroot.lmbridge.speech.VadOptions
import com.isroot.lmbridge.speech.VoiceActivityDetector

/**
 * 16kHz 오디오 스트림 → 발화 구간([SpeechPiece]). LMBridge 음성 모듈의 VAD·화자 임베딩을 쓴다.
 *
 * - 말이 멈춘 지점(0.5초 이상 무음)에서 자르고, 한 발화가 20초를 넘으면 강제로 자른다.
 * - 화자 분리를 켜면 발화마다 임베딩을 구해 실시간 화자 번호를 붙인다(1초 미만 발화는 미상).
 *
 * 한 코루틴에서만 호출한다.
 */
class SpeechSegmenter(
    vadModel: LocalSpeechModel,
    speakerModel: LocalSpeechModel?,
    clusterThreshold: Float = 0.5f,
) : AutoCloseable {

    private val vad = VoiceActivityDetector.create(vadModel, VadOptions(minSilenceSeconds = 0.5f, maxSpeechSeconds = 20f))
    private val embedder = speakerModel?.let { SpeakerEmbedder.create(it, numThreads = 2) }
    private val clusterer = OnlineSpeakerClusterer(clusterThreshold)

    val totalSamples: Long get() = vad.totalSamples
    val speakerCount: Int get() = clusterer.speakerCount

    fun accept(samples: FloatArray, count: Int, onPiece: (SpeechPiece) -> Unit) =
        vad.accept(samples, count).forEach { onPiece(piece(it)) }

    fun flush(onPiece: (SpeechPiece) -> Unit) = vad.flush().forEach { onPiece(piece(it)) }

    private fun piece(seg: com.isroot.lmbridge.speech.SpeechSegment): SpeechPiece {
        val emb = embedder?.embed(seg.samples)
        return SpeechPiece(seg.startSample, seg.samples, emb?.let(clusterer::assign), emb)
    }

    override fun close() {
        vad.release()
        embedder?.release()
    }
}
