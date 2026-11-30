package com.isroot.meetingminutes.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 16-bit mono WAV를 이어 쓰는 기록기. 일정 간격으로 헤더의 길이 필드를 갱신하므로
 * 앱이 중간에 종료돼도 그때까지의 녹음은 재생 가능한 WAV로 남는다([repairHeader]로 복구).
 */
class WavFileWriter(file: File, private val sampleRate: Int = FileAudioDecoder.TARGET_RATE) : AutoCloseable {
    private val raf = RandomAccessFile(file, "rw")
    private var dataBytes: Long
    private var sinceHeader = 0L

    init {
        if (raf.length() < Wav.HEADER_SIZE) {
            raf.setLength(0)
            raf.write(Wav.header(0, sampleRate))
            dataBytes = 0
        } else {
            dataBytes = raf.length() - Wav.HEADER_SIZE // 이어쓰기(복구 후 재개)
        }
        raf.seek(raf.length())
    }

    val durationMs: Long get() = dataBytes / 2 * 1000 / sampleRate

    fun write(samples: FloatArray, count: Int) {
        val bb = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) bb.putShort((samples[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        raf.write(bb.array())
        dataBytes += count * 2
        sinceHeader += count
        if (sinceHeader >= sampleRate * 5L) { patchHeader(); sinceHeader = 0 }
    }

    private fun patchHeader() {
        val pos = raf.filePointer
        raf.seek(0)
        raf.write(Wav.header(dataBytes.toInt(), sampleRate))
        raf.seek(pos)
    }

    override fun close() {
        patchHeader()
        raf.fd.sync()
        raf.close()
    }

    companion object {
        /** 중간 종료로 헤더가 실제 길이와 다를 때 파일 크기에 맞춰 고친다. */
        fun repairHeader(file: File, sampleRate: Int = FileAudioDecoder.TARGET_RATE) {
            if (!file.isFile || file.length() < Wav.HEADER_SIZE) return
            RandomAccessFile(file, "rw").use { raf ->
                val data = raf.length() - Wav.HEADER_SIZE
                raf.seek(0)
                raf.write(Wav.header((data - data % 2).toInt(), sampleRate))
            }
        }
    }
}
