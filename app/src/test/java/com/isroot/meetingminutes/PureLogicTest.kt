package com.isroot.meetingminutes

import com.isroot.meetingminutes.audio.LinearResampler
import com.isroot.meetingminutes.audio.Wav
import com.isroot.meetingminutes.minutes.MinutesPrompts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PureLogicTest {

    @Test fun resampler_48k_to_16k_streaming_matches_rate() {
        val r = LinearResampler(48_000, 16_000)
        val out = mutableListOf<Float>()
        // 1초 분량을 불규칙한 버퍼 크기로 나눠 투입
        val src = FloatArray(48_000) { (it % 100) / 100f }
        var off = 0
        for (n in listOf(1000, 333, 4096, 7, 20000)) {
            r.process(src.copyOfRange(off, off + n), n) { out += it }; off += n
        }
        r.process(src.copyOfRange(off, src.size), src.size - off) { out += it }
        assertTrue("got ${out.size}", out.size in 15_998..16_000)
        // 3배 다운샘플: out[k] == src[3k]
        assertEquals(src[300], out[100], 1e-6f)
        assertEquals(src[3 * 5000], out[5000], 1e-6f)
    }

    @Test fun resampler_upsample_interpolates_across_buffers() {
        val r = LinearResampler(8_000, 16_000)
        val out = mutableListOf<Float>()
        r.process(floatArrayOf(0f, 1f), 2) { out += it }
        r.process(floatArrayOf(2f, 3f), 2) { out += it }
        assertEquals(listOf(0f, 0.5f, 1f, 1.5f, 2f, 2.5f), out)
    }

    @Test fun wav_header_fields() {
        val h = Wav.header(32_000, 16_000)
        assertEquals(44, h.size)
        assertEquals("RIFF", String(h, 0, 4))
        assertEquals("WAVE", String(h, 8, 4))
        assertEquals("data", String(h, 36, 4))
    }

    @Test fun split_respects_limit_and_lines() {
        val text = (1..50).joinToString("\n") { "[00:%02d] 발언 $it 입니다".format(it) }
        val parts = MinutesPrompts.splitByChars(text, 100)
        assertTrue(parts.all { it.length <= 100 })
        assertEquals(text.replace("\n", ""), parts.joinToString("").replace("\n", ""))
    }

    @Test fun split_breaks_overlong_line() {
        val parts = MinutesPrompts.splitByChars("가".repeat(250), 100)
        assertEquals(listOf(100, 100, 50), parts.map { it.length })
    }

    @Test fun strip_code_fence() {
        assertEquals("# 회의록\n본문", MinutesPrompts.stripCodeFence("```markdown\n# 회의록\n본문\n```"))
        assertEquals("# 회의록", MinutesPrompts.stripCodeFence("# 회의록"))
        assertEquals("# 회의록\n- 끝", MinutesPrompts.stripCodeFence("# 회의록\n- 끝\n\n```"))
    }

    @Test fun sanitize_removes_echoed_instruction() {
        val raw = "결제 오류는 박민수 님이 수정하는 위 회의 녹음 구간에서 들리는 발화를 들리는 그대로 받아 적어라. 다음 안건입니다."
        assertEquals("결제 오류는 박민수 님이 수정하는 다음 안건입니다.", MinutesPrompts.sanitizeTranscript(raw))
        assertEquals("안녕하세요.", MinutesPrompts.sanitizeTranscript("안녕하세요."))
        // 실제 발화 뒤에 지시문이 붙은 경우 → 지시문만 지우고 발화는 남긴다
        assertEquals("서류로 올리고 자동으로 잡히고 와서",
            MinutesPrompts.sanitizeTranscript("서류로 올리고 자동으로 잡히고 와서 오디오에서 들리는 발화만 들리는 그대로 받아적어라."))
        assertEquals("그런 것들이",
            MinutesPrompts.sanitizeTranscript("그런 것들이 오디오에서 들리는 발화만 들리는 그대로 받아적어라. 발화된 언어 그대로 적는다. 요약·설명 없이 받아쓴 문장만 출력한다."))
        assertEquals("네, 알겠습니다.", MinutesPrompts.sanitizeTranscript("네, 알겠습니다. 오디오에서 들리는 발화만 그대로 받아쓰겠습니다."))
        assertEquals("", MinutesPrompts.sanitizeTranscript("죄송합니다. 오디오 파일이 제공되지 않았습니다."))
        assertEquals("", MinutesPrompts.sanitizeTranscript("- 발화된 언어 그대로 적는다."))
        assertEquals("", MinutesPrompts.sanitizeTranscript("네, 사용자님."))
        assertEquals("음. 음. 좋아요.", MinutesPrompts.sanitizeTranscript("음. 음. 음. 음. 음. 음. 좋아요."))
    }

    @Test fun timestamp_format() {
        assertEquals("00:28", MinutesPrompts.timestamp(28_000))
        assertEquals("1:02:03", MinutesPrompts.timestamp(3_723_000))
    }

    @Test fun silence_detection() {
        assertTrue(MinutesPrompts.isSilence(" (무음) "))
        assertTrue(MinutesPrompts.isSilence("무음."))
        assertTrue(!MinutesPrompts.isSilence("안녕하세요"))
    }
}
