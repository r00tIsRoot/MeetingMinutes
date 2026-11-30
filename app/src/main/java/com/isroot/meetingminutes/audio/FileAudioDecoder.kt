package com.isroot.meetingminutes.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteOrder

/**
 * 기기 내 녹음 파일(m4a·mp3·aac·ogg·wav 등 MediaCodec이 디코드 가능한 형식)을
 * **16kHz mono float** 블록으로 스트리밍 디코드한다. 전체 파일을 메모리에 올리지 않는다.
 */
object FileAudioDecoder {
    const val TARGET_RATE = 16_000
    private const val TIMEOUT_US = 10_000L

    /** @return 오디오 길이(ms, 알 수 없으면 0) */
    suspend fun decode(
        context: Context,
        uri: Uri,
        onSamples: suspend (FloatArray, Int) -> Unit,
        onProgress: (Float) -> Unit = {},
    ): Long {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)
        val trackIndex = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: run {
            extractor.release()
            throw IllegalArgumentException("오디오 트랙을 찾을 수 없습니다.")
        }
        extractor.selectTrack(trackIndex)
        val inputFormat = extractor.getTrackFormat(trackIndex)
        val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
        val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) inputFormat.getLong(MediaFormat.KEY_DURATION) else 0L

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(inputFormat, null, null, 0)
        codec.start()

        var sampleRate = inputFormat.intOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: TARGET_RATE
        var channels = inputFormat.intOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: 1
        var floatPcm = false
        var resampler = LinearResampler(sampleRate, TARGET_RATE)
        var mono = FloatArray(0)
        val out = FloatArray(8192)
        var outCount = 0

        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        try {
            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(inBuf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        sampleRate = f.intOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: sampleRate
                        channels = f.intOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: channels
                        floatPcm = f.intOrNull(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        resampler = LinearResampler(sampleRate, TARGET_RATE)
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)!!.order(ByteOrder.nativeOrder())
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        val bytesPerSample = if (floatPcm) 4 else 2
                        val frames = info.size / (bytesPerSample * channels)
                        if (mono.size < frames) mono = FloatArray(frames)
                        for (i in 0 until frames) {
                            var acc = 0f
                            for (c in 0 until channels) acc += if (floatPcm) outBuf.float else outBuf.short / 32768f
                            mono[i] = acc / channels
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        val pending = ArrayList<FloatArray>()
                        resampler.process(mono, frames) { s ->
                            out[outCount++] = s
                            if (outCount == out.size) { pending += out.copyOf(); outCount = 0 }
                        }
                        for (block in pending) onSamples(block, block.size)
                        if (durationUs > 0) onProgress((info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f))
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            if (outCount > 0) onSamples(out.copyOf(outCount), outCount)
        } finally {
            runCatching { codec.stop() }
            codec.release()
            extractor.release()
        }
        onProgress(1f)
        return durationUs / 1000
    }
}

private fun MediaFormat.intOrNull(key: String): Int? = if (containsKey(key)) getInteger(key) else null
