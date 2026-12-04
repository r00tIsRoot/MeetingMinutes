package com.isroot.meetingminutes

import com.isroot.meetingminutes.minutes.MinutesExtract
import com.isroot.meetingminutes.minutes.MinutesExtract.Item
import com.isroot.meetingminutes.minutes.MinutesExtract.Kind
import com.isroot.meetingminutes.minutes.MinutesExtract.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MinutesExtractTest {

    @Test fun parseTranscript_keepsUtterances_andAppendsLooseLines() {
        val u = MinutesExtract.parseTranscript("[00:14] 화자1: 안녕하세요\n이어지는 줄\n[01:02] 화자2: 시작하죠\n[01:05] 혼자 말\n")
        assertEquals(3, u.size)
        assertEquals(1, u[0].id); assertEquals("화자1", u[0].speaker); assertEquals("안녕하세요 이어지는 줄", u[0].text)
        assertEquals(null, u[2].speaker); assertEquals("01:05", u[2].time)
    }

    @Test fun batches_respectLimit_andNeverSplitUtterance() {
        val u = (1..10).map { MinutesExtract.Utterance(it, "", "화자1", "가".repeat(300)) }
        val b = MinutesExtract.batches(u, 1000)
        assertEquals(listOf(3, 3, 3, 1), b.map { it.size })
        assertTrue(b.all { bt -> bt.sumOf { it.text.length } <= 1000 })
        // 혼자 넘는 발언은 잘라서 단독
        val big = MinutesExtract.batches(listOf(MinutesExtract.Utterance(1, "", null, "나".repeat(2500))), 1000)
        assertEquals(1, big.size); assertEquals(1000, big[0][0].text.length)
    }

    @Test fun parseExtraction_isLenient() {
        // 실제 E2B 출력(2026-12-04): 줄바꿈 누락, 머리말 "종류", 화자 칸 누락, 의미 없는 짧은 내용
        val raw = """
            종류|U1|화자4|수치 정화 필요, 데이터 재설정 논의 필요
            일정|U7|화자2|오후 3시 시널까지 중간 논의 예정
            제안|U13|화자2|클로닝을 통한 데이터 활용 방안 모색종류|U14|화자3|데이터 저장 방식에 대한 고민
            결정|U18|화자3|수용
            반론|U27|화자2|단점 부각에 대한 애매함 제기주제|U28|-|판매의 장단점 비교
            반론|U31|요약 정확도 측정 기준의 모호성 지적
            할 일|U34|화자2|AI 요약 동작 파악
        """.trimIndent()
        val items = MinutesExtract.parseExtraction(raw)
        assertEquals(listOf(Kind.SCHEDULE, Kind.PROPOSAL, Kind.OBJECTION, Kind.TOPIC, Kind.OBJECTION, Kind.TODO), items.map { it.kind })
        assertEquals("클로닝을 통한 데이터 활용 방안 모색", items[1].text)
        assertEquals("단점 부각에 대한 애매함 제기", items[2].text)
        assertEquals("판매의 장단점 비교", items[3].text)
        assertEquals(31, items[4].uttId); assertEquals(null, items[4].speaker); assertEquals("요약 정확도 측정 기준의 모호성 지적", items[4].text)
        assertEquals(34, items[5].uttId)
    }

    @Test fun assignTopics_usesNearestPrecedingTopic_thenFallback() {
        val items = listOf(
            Item(Kind.TOPIC, 3, null, "데이터 수집"),
            Item(Kind.PROPOSAL, 1, "화자1", "앞쪽 제안"),
            Item(Kind.TOPIC, 10, null, "리뷰 신뢰도"),
            Item(Kind.OBJECTION, 12, "화자2", "AI 리뷰 우려"),
            Item(Kind.PROPOSAL, 5, "화자2", "바코드 DB"),
        )
        val t = MinutesExtract.assignTopics(items, "이전 주제").filter { it.kind != Kind.TOPIC }.associate { it.text to it.topic }
        assertEquals("데이터 수집", t["앞쪽 제안"]) // 앞 주제 없음 → 묶음 첫 주제
        assertEquals("리뷰 신뢰도", t["AI 리뷰 우려"])
        assertEquals("데이터 수집", t["바코드 DB"])
        val none = MinutesExtract.assignTopics(listOf(Item(Kind.TODO, 2, null, "할 일 하나")), "이전 주제")
        assertEquals("이전 주제", none.single().topic)
    }

    @Test fun organize_mergesSimilarTopics_capsCount_andCollectsKinds() {
        fun i(k: Kind, id: Int, topic: String, text: String) = Item(k, id, "화자1", text, topic)
        val items = listOf(
            i(Kind.PROPOSAL, 1, "데이터 수집 방안", "올리브영 바코드"),
            i(Kind.OBJECTION, 2, "데이터수집 방안", "크롤링 차단 우려"),
            i(Kind.DECISION, 3, "일정", "오후 3시 회의 합류"),
            i(Kind.SCHEDULE, 3, "일정", "오후 3시 회의"),
            i(Kind.TODO, 4, "리뷰", "AI 요약 동작 파악"),
            i(Kind.PROPOSAL, 5, "기타1", "a 내용"),
            i(Kind.PROPOSAL, 6, "기타2", "b 내용"),
            i(Kind.PROPOSAL, 6, "기타2", "b 내용"), // 중복
        )
        val d = MinutesExtract.organize(items, maxTopics = 4)
        assertEquals(4, d.topics.size)
        assertEquals("데이터 수집 방안", d.topics[0].name)
        assertEquals(2, d.topics[0].items.size)
        assertEquals(listOf("오후 3시 회의 합류"), d.decisions.map { it.text })
        assertEquals(listOf("AI 요약 동작 파악"), d.todos.map { it.text })
        assertEquals(listOf("크롤링 차단 우려"), d.objections.map { it.text })
        assertEquals(1, d.topics.flatMap { it.items }.count { it.text == "b 내용" })
    }

    @Test fun splitTemplate_findsRoles_andKeepsHead() {
        val t = "# 회의록\n\n| 항목 | 내용 |\n|---|---|\n| 회의명 | {{회의명}} |\n\n## 1. 회의 목적\n{{목적}}\n\n## 2. 주요 안건\n1. {{안건}}\n\n## 3. 논의 내용\n### {{안건}}\n- x\n\n" +
            "## 4. 결정 사항\n- y\n\n## 5. 액션 아이템\n| 담당자 | 할 일 | 기한 |\n|---|---|---|\n| a | b | c |\n\n## 6. 차기 회의\n- z\n\n## 7. 비고\n- w"
        val p = MinutesExtract.splitTemplate(t)
        assertTrue(p.head.startsWith("# 회의록") && "{{회의명}}" in p.head)
        assertEquals(listOf(Role.PURPOSE, Role.AGENDA, Role.DISCUSSION, Role.DECISIONS, Role.ACTIONS, Role.NEXT, Role.OTHER), p.sections.map { it.role })
        assertTrue(MinutesExtract.splitTemplate("제목 없는 양식\n{{내용}}").sections.isEmpty())
    }

    @Test fun actionTable_keepsHeader_andFillsRows() {
        val body = "| 담당자 | 할 일 | 기한 |\n|--------|-------|------|\n| {{담당자}} | {{할 일}} | {{기한}} |"
        val t = MinutesExtract.actionTable(body, listOf(Item(Kind.TODO, 1, "화자2", "화자3이 결제 로그 확인 다음 주까지")))
        val lines = t.lines()
        assertEquals(3, lines.size)
        assertEquals("| 화자3 | 화자3이 결제 로그 확인 다음 주까지 | 다음 주 |", lines[2])
        assertFalse("{{" in MinutesExtract.actionTable(body, emptyList()))
    }

    @Test fun overviewAndBullets_parse() {
        assertEquals("리뷰 기능 검토" to "단점 요약 기능을 검토한다.", MinutesExtract.parseOverview("회의명: 리뷰 기능 검토\n목적: 단점 요약 기능을 검토한다."))
        assertEquals(listOf("- 하나", "- 둘"), MinutesExtract.bullets("```\n- 하나\n* 둘\n설명 문장\n- \n```"))
        assertEquals("값 확인 필요 끝", MinutesExtract.fillLeftovers("값 {{장소}} 끝"))
    }

    @Test fun pointKind_tidy_andEchoedTags() {
        val items = MinutesExtract.parseExtraction("요지|U2|화자1|결제 실패율 3%로 증가\n설명|U3|화자1|불편 4가지 조사")
        assertEquals(listOf(Kind.POINT, Kind.POINT), items.map { it.kind })
        val d = MinutesExtract.organize(listOf(Item(Kind.TODO, 1, null, "퇴마에서와 함께 가기", "일정"), Item(Kind.SCHEDULE, 1, null, "오후 3시 회의", "일정")))
        val tidy = MinutesExtract.parseTidy("일정|오늘 오후 3시 회의에 함께 참석\n결정|-\n잡설", d)
        assertEquals(listOf("오늘 오후 3시 회의에 함께 참석"), tidy.schedules.map { it.text })
        assertTrue(tidy.todos.isEmpty()) // 뜻이 안 되는 항목은 모델이 버림
        assertEquals(d, MinutesExtract.parseTidy("응답 없음", d)) // 못 읽으면 원래 목록
        assertEquals(listOf("- 우려: 측정 기준 불명확", "- 바코드로 DB 구축"), MinutesExtract.bullets("- [반론] 측정 기준 불명확\n- [제안] 바코드로 DB 구축"))
    }
}
