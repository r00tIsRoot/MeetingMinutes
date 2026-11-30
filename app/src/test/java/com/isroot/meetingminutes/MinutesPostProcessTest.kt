package com.isroot.meetingminutes

import com.isroot.meetingminutes.minutes.MinutesPostProcess
import com.isroot.meetingminutes.minutes.MinutesPostProcess.KnownFields
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** S948N·E4B 실측 회의록(2026-11-30)에서 나온 깨짐 유형을 재현한다(문장은 예시). */
class MinutesPostProcessTest {
    private val known = KnownFields(linkedMapOf("일시" to "2026-11-19", "참석자" to "화자1, 화자2, 화자3, 화자4 (목소리로 구분)"))

    @Test fun prefill_fillsKnownPlaceholders_only() {
        val t = "| 일시 | {{일시}} |\n| 참석자 | {{참석자 목록}} |\n| 장소 | {{장소}} |"
        assertEquals(
            "| 일시 | 2026-11-19 |\n| 참석자 | 화자1, 화자2, 화자3, 화자4 (목소리로 구분) |\n| 장소 | {{장소}} |",
            MinutesPostProcess.prefillTemplate(t, known),
        )
    }

    @Test fun restoreKnownRows_fixesBrokenDate() {
        assertEquals("| 일시 | 2026-11-19 |", MinutesPostProcess.restoreKnownRows("| 일시 | 200000-11-19 |", known))
        assertEquals("| 장소 | 확인 필요 |", MinutesPostProcess.restoreKnownRows("| 장소 | 확인 필요 |", known))
    }

    @Test fun speakerLabels_normalized_onlyForExistingSpeakers() {
        val md = "- 화2: 일정을 다시 잡자\n- 2: 시안을 먼저 보자\n- 화자 3: 의견\n- 화9: 없는 화자\n- 2026년 계획"
        assertEquals(
            "- 화자2: 일정을 다시 잡자\n- 화자2: 시안을 먼저 보자\n- 화자3: 의견\n- 화9: 없는 화자\n- 2026년 계획",
            MinutesPostProcess.fixSpeakerLabels(md, 4),
        )
    }

    @Test fun collapseRepeats_fixesStutter_keepsNumbers() {
        assertEquals("달걀 모양 초콜릿 언급", MinutesPostProcess.collapseRepeats("달걀 모양 초콜릿릿릿릿 언급"))
        assertEquals("| 할 일 | 기한 |", MinutesPostProcess.collapseRepeats("| 할 일 일 | 기한 |"))
        assertEquals("예산 300억 중 120억, 1111", MinutesPostProcess.collapseRepeats("예산 300억 중 120억, 1111"))
    }

    @Test fun brokenTableLines_dropped_validTableKept() {
        val md = "| 항목 | 내용 |\n|------|------|\n|\n| 회의명 | 스크럼 |\n\n|---|---|---|\n|---|"
        val out = MinutesPostProcess.dropBrokenTableLines(md)
        assertTrue(out.contains("|------|------|"))
        assertFalse(out.lines().any { it.trim() == "|" })
        assertFalse(out.contains("|---|---|---|"))
    }

    @Test fun dateFromFileName_variants() {
        assertEquals("2026-11-19", MinutesPostProcess.dateFromFileName("261119_dailyScrum.aac"))
        assertEquals("2026-11-19", MinutesPostProcess.dateFromFileName("20261119_회의.m4a"))
        assertEquals("2026-11-19", MinutesPostProcess.dateFromFileName("회의 2026-11-19.m4a"))
        assertEquals(null, MinutesPostProcess.dateFromFileName("meeting.m4a"))
    }
}

class BudgetTest {
    private val gb = 1024L * 1024 * 1024

    @Test fun largeDevice_kv8k_fp32_directFitsKv() {
        val b = com.isroot.meetingminutes.engine.Budget.forDevice(16 * gb)
        assertEquals(8192, b.maxNumTokens); assertTrue(b.gpuFp32)
        assertEquals(2048, b.outputTokens)
        // 입력(1.5자/토큰 가정) + 지시·양식 600 + 출력이 KV 안에 들어가야 한다
        assertTrue(b.directLimitChars / 1.5 + 600 + b.outputTokens <= b.maxNumTokens)
        assertTrue(b.blockChars < b.directLimitChars)
    }

    @Test fun smallDevice_fp16_inputBelowCorruptionLength() {
        val b = com.isroot.meetingminutes.engine.Budget.forDevice(4 * gb)
        assertEquals(4096, b.maxNumTokens); assertFalse(b.gpuFp32)
        // FP16 GPU는 입력 약 4,000자부터 깨졌다 → 녹취 상한 + 지시·양식(약 1,000자)이 그보다 짧아야 한다
        assertTrue(b.directLimitChars + 1000 < 4000)
    }
}
