package com.isroot.meetingminutes.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlin.concurrent.thread

/** 마이크에서 16kHz mono PCM을 받아 float 블록(약 0.1초)으로 내보낸다. 수집을 멈추면 녹음도 멈춘다. */
object MicRecorder {
    private const val RATE = FileAudioDecoder.TARGET_RATE

    @SuppressLint("MissingPermission") // 호출 전에 RECORD_AUDIO 권한을 확인한다
    fun stream(): Flow<FloatArray> = callbackFlow {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, // 음성 인식용 경로(과도한 AGC/노이즈 처리 회피)
            RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, RATE * 2), // 최소 1초 버퍼
        )
        check(record.state == AudioRecord.STATE_INITIALIZED) { "마이크를 열 수 없습니다." }
        record.startRecording()
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val reader = thread(name = "mic-reader") {
            val shorts = ShortArray(RATE / 10)
            while (running.get()) {
                val n = record.read(shorts, 0, shorts.size)
                if (n <= 0) continue
                val f = FloatArray(n) { shorts[it] / 32768f }
                trySendBlocking(f)
            }
        }
        awaitClose {
            running.set(false)
            reader.join(500)
            runCatching { record.stop() }
            record.release()
        }
    }.flowOn(Dispatchers.IO)
}
