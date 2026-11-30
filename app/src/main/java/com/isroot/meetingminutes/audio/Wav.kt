package com.isroot.meetingminutes.audio

import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 16-bit PCM WAV 쓰기 유틸. litertlm 오디오 입력은 WAV를 디코드할 수 있다. */
object Wav {
    const val HEADER_SIZE = 44

    fun header(dataBytes: Int, sampleRate: Int, channels: Int = 1): ByteArray {
        val byteRate = sampleRate * channels * 2
        return ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataBytes)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)                       // PCM fmt chunk size
            putShort(1)                      // audio format = PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort((channels * 2).toShort()) // block align
            putShort(16)                     // bits per sample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes)
        }.array()
    }

    /** [write]로 만든 16-bit mono WAV를 float로 읽는다(대기열 구간 파일용). */
    fun readMono16(file: File): FloatArray {
        val bytes = file.readBytes()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val n = (bytes.size - HEADER_SIZE) / 2
        return FloatArray(n) { bb.getShort(HEADER_SIZE + it * 2) / 32768f }
    }

    fun write(file: File, samples: ShortArray, count: Int, sampleRate: Int) {
        val data = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) data.putShort(samples[i])
        FileOutputStream(file).use { out ->
            out.write(header(count * 2, sampleRate))
            out.write(data.array())
        }
    }
}
