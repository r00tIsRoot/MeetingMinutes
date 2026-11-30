package com.isroot.meetingminutes

import com.isroot.meetingminutes.minutes.MinutesPrompts
import com.isroot.meetingminutes.pipeline.MeetingPipeline
import com.isroot.lmbridge.speech.Agglomerative
import com.isroot.lmbridge.speech.OnlineSpeakerClusterer
import com.isroot.meetingminutes.segment.SpeechPiece
import com.isroot.meetingminutes.segment.TranscriptionUnit
import com.isroot.meetingminutes.segment.UtteranceGrouper
import com.isroot.meetingminutes.session.MeetingSession
import com.isroot.meetingminutes.session.SessionMeta
import com.isroot.meetingminutes.session.SessionSource
import com.isroot.meetingminutes.session.SessionState
import com.isroot.meetingminutes.session.TranscriptEntry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

class PipelineLogicTest {

    @get:Rule val tmp = TemporaryFolder()

    private val rnd = Random(7)
    private fun voice(seed: Int) = FloatArray(32) { Random(seed).nextFloat() - 0.5f }.let { base ->
        { FloatArray(32) { i -> base[i] + (rnd.nextFloat() - 0.5f) * 0.05f } }
    }

    @Test fun online_clusterer_separates_two_voices() {
        val a = voice(1); val b = voice(2)
        val c = OnlineSpeakerClusterer(0.7f)
        val ids = listOf(a(), a(), b(), a(), b(), b()).map(c::assign)
        assertEquals(listOf(0, 0, 1, 0, 1, 1), ids)
        assertEquals(2, c.speakerCount)
    }

    @Test fun agglomerative_relabels_by_first_appearance_and_skips_null() {
        val a = voice(1); val b = voice(2); val c = voice(3)
        val labels = Agglomerative.cluster(listOf(b(), a(), null, b(), c(), a()), threshold = 0.7f)
        assertArrayEquals(intArrayOf(0, 1, -1, 0, 2, 1), labels)
    }

    @Test fun agglomerative_merges_tiny_clusters_and_caps_count() {
        val a = voice(1); val b = voice(2); val c = voice(3)
        val embs = listOf(a(), a(), b(), b(), c())
        val secs = listOf(20.0, 20.0, 20.0, 20.0, 3.0) // c는 3초뿐 → 가장 가까운 군집으로
        val merged = Agglomerative.cluster(embs, 0.7f, weights = secs)
        assertEquals(2, merged.distinct().size)
        val capped = Agglomerative.cluster(embs, 0.7f, maxClusters = 1)
        assertEquals(setOf(0), capped.toSet())
    }

    @Test fun attendee_count() {
        assertEquals(3, MeetingPipeline.attendeeCount("회의명: 스크럼\n참석자: 김철수, 이영희, 박민수"))
        assertEquals(null, MeetingPipeline.attendeeCount("회의명: 스크럼"))
    }

    private fun piece(startSec: Float, durSec: Float, speaker: Int?) =
        SpeechPiece((startSec * 16000).toLong(), FloatArray((durSec * 16000).toInt()), speaker, speaker?.let { FloatArray(4) { _ -> 1f } })

    @Test fun grouper_splits_on_speaker_change_gap_and_length() {
        val out = mutableListOf<TranscriptionUnit>()
        val g = UtteranceGrouper(maxSeconds = 25f, maxGapSeconds = 3f) { out += it }
        g.add(piece(0f, 5f, 0))
        g.add(piece(5.5f, 0.5f, null))  // 짧은 맞장구 → 현재 묶음에 붙음
        g.add(piece(6.5f, 4f, 0))
        g.add(piece(11f, 4f, 1))       // 화자 변경 → 끊김
        g.add(piece(20f, 3f, 1))       // 간격 5초 → 끊김
        g.add(piece(23.5f, 20f, 1))    // 3+20+0.3 < 25
        g.add(piece(44f, 5f, 1))       // 길이 초과 → 끊김
        g.flush()
        assertEquals(listOf(0, 1, 1, 1), out.map { it.speaker })
        assertEquals(4, out.size)
        assertEquals((5 + 0.5 + 4 + 0.6) * 16000, out[0].samples.size.toDouble(), 1.0)
        assertEquals(0L, out[0].startSample)
        assertEquals((10.5f * 16000).toLong(), out[0].endSample)
    }

    @Test fun grouper_flushes_when_idle() {
        val out = mutableListOf<TranscriptionUnit>()
        val g = UtteranceGrouper { out += it }
        g.add(piece(0f, 3f, 0))
        g.flushIfIdle((4f * 16000).toLong())
        assertTrue(out.isEmpty())
        g.flushIfIdle((5.5f * 16000).toLong())
        assertEquals(1, out.size)
    }

    @Test fun revision_guard() {
        assertTrue(MinutesPrompts.acceptRevision("그럼 제 오류는 수정하는", "그럼 결제 오류는 수정하는"))
        assertFalse(MinutesPrompts.acceptRevision("짧은 문장", "짧은 문장을 아주 길게 바꾸어 새로 만든 내용이 잔뜩 들어간 문장"))
        assertFalse(MinutesPrompts.acceptRevision("문장", ""))
    }

    @Test fun glossary_parse_and_initial() {
        assertEquals(listOf("박민수", "결제 모듈", "시안"), MinutesPrompts.parseGlossary("- 박민수, 결제 모듈, 시안, 가"))
        assertEquals(listOf("주간 개발 회의", "김철수", "이영희"),
            MeetingPipeline.initialGlossary("회의명: 주간 개발 회의\n참석자: 김철수, 이영희\n일시: 2026-11-19"))
    }

    @Test fun whisper_hallucination_filter() {
        assertTrue(MinutesPrompts.isAsrHallucination("다음 영상"))
        assertTrue(MinutesPrompts.isAsrHallucination("시청해 주셔서 감사합니다."))
        assertFalse(MinutesPrompts.isAsrHallucination("구독 사업을 할 때는 마케팅 방식이 달랐어요"))
        assertFalse(MinutesPrompts.isAsrHallucination("네, 감사합니다. 네."))
    }

    @Test fun cer_basic() {
        assertEquals(0.0, MinutesPrompts.cer("결제 오류", "결제오류"), 1e-9)
        assertEquals(0.25, MinutesPrompts.cer("결제오류", "제오류"), 1e-9)
    }

    @Test fun session_queue_and_log_roundtrip() {
        val meta = SessionMeta("s1", 0, SessionSource.MIC, "a", "", "t", true, true, SessionState.RECORDING, false, 0)
        val s = MeetingSession.create(tmp.root, meta)
        s.enqueue(1, FloatArray(1600), 0, 100, 0, floatArrayOf(1f, 0f))
        s.enqueue(2, FloatArray(1600), 100, 200, null, null)
        val q = s.pendingUnits()
        assertEquals(listOf(1, 2), q.map { it.index })
        assertEquals(null, q[1].speaker)
        s.appendTranscript(TranscriptEntry(1, 0, 100, 0, "제 오류", "제 오류", floatArrayOf(1f, 0f)))
        s.removeFromQueue(q[0])
        s.appendRevision(1, "결제 오류")
        s.transcriptFile.appendText("{\"t\":\"u\",\"i\":9") // 강제 종료로 잘린 줄
        val t = s.readTranscript()
        assertEquals(1, t.size)
        assertEquals("결제 오류", t[0].text)
        assertEquals("제 오류", t[0].raw)
        assertTrue(t[0].revised)
        assertEquals(3, s.nextIndex())
        assertEquals(listOf(2), s.pendingUnits().map { it.index })
    }

    @Test fun build_transcript_with_speakers() {
        val a = voice(1); val b = voice(2)
        val entries = listOf(
            TranscriptEntry(1, 0, 1000, 0, "", "안녕하세요", a()),
            TranscriptEntry(2, 1000, 2000, 1, "", "네", null),
            TranscriptEntry(3, 2000, 3000, 1, "", "진행 상황입니다", b()),
            TranscriptEntry(4, 3000, 4000, 0, "", "", a()),
        )
        val (text, n) = MeetingPipeline.buildTranscript(entries, diarize = true)
        assertEquals(2, n)
        assertEquals("[00:00] 화자1: 안녕하세요\n[00:01] 화자1: 네\n[00:02] 화자2: 진행 상황입니다", text)
    }
}
