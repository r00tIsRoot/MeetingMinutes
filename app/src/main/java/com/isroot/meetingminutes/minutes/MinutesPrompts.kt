package com.isroot.meetingminutes.minutes

/** 회의록 파이프라인의 프롬프트와 순수 텍스트 유틸(기기 없이 단위 테스트 가능). */
object MinutesPrompts {

    const val SILENCE_MARK = "(무음)"

    // ── 2) 교정(다음 발언까지 들은 뒤 이전 발언을 다시 다듬기) ─────────────

    const val REVISE_SYSTEM =
        "너는 음성 인식 결과를 교정하는 편집자다. 잘못 들린 단어만 고치고 내용을 바꾸거나 더하지 않는다."

    fun reviseUser(before: String, target: String, after: String, glossary: Collection<String>): String =
        buildString {
            append("아래 [교정 대상]은 회의 음성 인식 결과다. 앞뒤 문맥을 보고 잘못 인식된 단어만 바로잡아라.\n")
            append("규칙:\n")
            append("- 발음이 비슷해 잘못 적힌 단어, 띄어쓰기, 문장부호만 고친다.\n")
            append("- 문장을 새로 만들거나 빼거나 요약하지 않는다. 확실하지 않으면 그대로 둔다.\n")
            append("- 교정된 [교정 대상] 문장만 출력한다(앞뒤 문맥은 출력하지 않는다).\n\n")
            if (glossary.isNotEmpty()) append("[이름·용어] ").append(glossary.joinToString(", ")).append("\n\n")
            if (before.isNotBlank()) append("[앞 문맥]\n").append(before.trim()).append("\n\n")
            append("[교정 대상]\n").append(target.trim()).append("\n\n")
            if (after.isNotBlank()) append("[뒤 문맥]\n").append(after.trim()).append('\n')
        }

    /** 교정 결과가 원문과 길이가 크게 다르면(창작·누락 의심) 원문을 유지한다. */
    fun acceptRevision(original: String, revised: String): Boolean {
        val r = revised.trim()
        if (r.isEmpty() || isSilence(r)) return false
        val ratio = r.length.toDouble() / original.trim().length.coerceAtLeast(1)
        return ratio in 0.7..1.3
    }

    // ── 3) 용어집 ─────────────────────────────────────────────────────────

    const val GLOSSARY_SYSTEM = "너는 회의 녹취에서 고유명사를 뽑는 도구다."

    fun glossaryUser(text: String): String =
        "다음 회의 녹취에 나온 사람 이름, 조직·팀 이름, 제품·프로젝트 이름, 전문용어를 쉼표로 구분해 나열하라. " +
            "일반 단어는 빼고, 목록만 출력한다.\n\n[녹취]\n$text"

    fun parseGlossary(text: String, max: Int = 12): List<String> =
        text.split(',', '、', '\n', '·')
            .map { it.trim().trim('-', '*', '•', ' ', '.', '"', '\'') }
            .filter { it.length in 2..20 && it.count { c -> c == ' ' } <= 1 && !isSilence(it) }
            .distinct()
            .take(max)

    // ── 4) 요약 메모 · 회의록 ──────────────────────────────────────────────

    const val NOTES_SYSTEM =
        "너는 회의 녹취록을 회의록 작성용 메모로 정리하는 비서다. 사실만 적고 추측하지 않는다."

    fun notesUser(part: String, index: Int, total: Int): String =
        "다음은 회의 녹취록의 일부($index/$total)다. 회의록 작성에 필요한 정보를 빠짐없이 불릿으로 정리하라.\n" +
            "- 논의된 주제와 각 주제의 핵심 발언(누가 말했는지 포함)\n" +
            "- 결정된 사항\n" +
            "- 할 일(담당자·기한이 언급되면 함께)\n" +
            "- 언급된 사람 이름, 날짜, 숫자, 고유명사\n" +
            "음성 인식 오류로 뜻이 통하지 않는 문장은 옮기지 않는다. 발언자는 녹취의 표기(화자N) 그대로 쓴다.\n" +
            "메모만 출력한다.\n\n" +
            "[녹취록]\n$part"

    const val MINUTES_SYSTEM =
        "너는 회의록 작성 전문가다. 주어진 양식의 구조(제목, 섹션 순서, 표 형식)를 그대로 지킨 " +
            "Markdown 문서만 출력한다. 자료에 없는 사실은 만들어내지 않는다."

    fun minutesUser(
        template: String,
        meetingInfo: String,
        material: String,
        materialIsNotes: Boolean,
        hasSpeakerLabels: Boolean = false,
        speakerLabels: List<String> = emptyList(),
    ): String =
        buildString {
            append("아래 [양식]에 맞춰 [회의 자료]를 바탕으로 회의록을 작성하라.\n\n")
            append("규칙:\n")
            append("- 양식의 제목·섹션 순서·표 구조를 그대로 유지한다.\n")
            append("- {{...}} 로 표시된 자리는 회의 자료의 내용으로 채우고, 중괄호는 남기지 않는다.\n")
            append("- 자료에서 확인되지 않는 항목은 \"확인 필요\"라고 적는다. 지어내지 않는다.\n")
            append("- 목록과 표의 행은 내용에 맞게 늘리거나 줄인다.\n")
            append("- 이미 값이 채워진 칸(일시·참석자 등)은 그대로 둔다.\n")
            append("- 회의 처음부터 끝까지 다룬 주제를 빠뜨리지 않되, 비슷한 주제는 하나로 묶어 안건은 최대 8개로 한다.\n")
            append("- 안건마다 핵심만 3~6개 불릿으로 쓴다. 녹취 문장을 그대로 옮기지 말고 요지를 정리한다.\n")
            append("- 발언을 따옴표로 인용하지 않는다.\n")
            append("- 음성 인식 오류로 뜻이 통하지 않는 발언은 쓰지 않는다(억지로 해석하지 않는다).\n")
            if (hasSpeakerLabels) {
                append("- 녹취의 \"화자N\"은 목소리로 구분한 발언자다. 녹취 내용으로 실명이 분명하면 실명을 쓰고 ")
                append("뒤에 \"(추정)\"을 붙인다. 분명하지 않으면 \"화자N\"을 그대로 쓴다.\n")
                if (speakerLabels.isNotEmpty()) append("- 발언자 표기는 다음 중 하나만 쓴다: ").append(speakerLabels.joinToString(", ")).append(".\n")
            }
            append("- 코드블록(```)으로 감싸지 말고 Markdown 본문만 출력한다.\n\n")
            append("[양식]\n").append(template.trim()).append("\n\n")
            if (meetingInfo.isNotBlank()) append("[회의 정보]\n").append(meetingInfo.trim()).append("\n\n")
            append(if (materialIsNotes) "[회의 자료 — 녹취 요약 메모]\n" else "[회의 자료 — 녹취록]\n")
            append(material.trim())
        }

    // ── 텍스트 유틸 ────────────────────────────────────────────────────────

    /** mm:ss 또는 h:mm:ss */
    fun timestamp(ms: Long): String {
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    /** 텍스트를 [maxChars] 이하 덩어리로 나눈다(가능하면 줄 경계에서). */
    fun splitByChars(text: String, maxChars: Int): List<String> {
        require(maxChars > 0)
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        fun push() { if (cur.isNotBlank()) out += cur.toString().trim(); cur.clear() }
        for (line in text.lines()) {
            var rest = line
            while (rest.length > maxChars) {
                push()
                out += rest.substring(0, maxChars)
                rest = rest.substring(maxChars)
            }
            if (cur.length + rest.length + 1 > maxChars) push()
            if (cur.isNotEmpty()) cur.append('\n')
            cur.append(rest)
        }
        push()
        return out
    }

    /** 모델이 ```markdown ... ``` 으로 감싸거나 끝에 ``` 만 남긴 경우 벗겨낸다. */
    fun stripCodeFence(text: String): String {
        var t = text.trim()
        if (t.startsWith("```")) t = t.substringAfter('\n', "")
        t = t.trimEnd()
        while (t.endsWith("```")) t = t.removeSuffix("```").trimEnd()
        return t.trim()
    }

    /**
     * 모델 출력에서 받아쓰기가 아닌 부분을 지운다.
     * - 지시문 되풀이: 실제 발화 뒤에 지시문이 이어 붙는 경우가 많아, **지시문 구절만** 지우고 앞의 발화는 남긴다.
     * - 응답·거절 문장: "네, 알겠습니다. …받아쓰겠습니다", "오디오 파일이 제공되지 않았습니다" 등.
     * - 반복 루프: 같은 문장이 3번 이상 연달아 나오면 1번만 남긴다.
     */
    private val INSTRUCTION_ECHO = listOf(
        Regex("""(?<=^|\s)((이|위|다음)\s+)?(회의\s*)?(오디오|녹음|음성)[^.\n]{0,15}(발화|말)[^.\n]{0,20}받아\s?(적어라|적어|적겠습니다|쓰겠습니다|씁니다|적습니다)[.]?"""),
        Regex("""-?\s*발화된 언어 그대로 적는다[.]?"""),
        Regex("""-?\s*요약·?설명 없이 받아쓴 문장만 출력한다[.]?"""),
        Regex("""-?\s*받아쓴 문장만 출력한다[.]?"""),
        Regex("""-?\s*참고 문맥은 철자 확인용이다[^.\n]*[.]?"""),
        Regex("""\[참고[^\]]*]"""),
    )
    // "네, 알겠습니다."는 실제 회의 발언일 수 있어 지우지 않는다(모델 응답인지 구분할 수 없음).
    private val ASSISTANT_CHATTER = listOf(
        Regex("""(?<=^|[.?!]\s)(죄송합니다[.,]?\s*)?[^.?!\n]*(오디오|음성)\s*(파일)?\s*(이|가)?\s*(제공되지|없습니다|들리지 않|포함되어 있지)[^.?!\n]*[.?!]?"""),
        Regex("""(네,?\s*)?사용자님[.,]?"""),
    )

    fun sanitizeTranscript(text: String): String {
        var t = INSTRUCTION_ECHO.fold(text) { acc, r -> r.replace(acc, " ") }
        t = ASSISTANT_CHATTER.fold(t) { acc, r -> r.replace(acc, " ") }
        t = collapseRepeats(t)
        return t.replace(Regex("""[ \t]{2,}"""), " ").replace(Regex("""\s+([.,?!])"""), "$1").trim().trim('-', ' ')
    }

    /** "음. 음. 음. 음." 처럼 같은 문장이 3번 이상 연달아 나오면 1번만 남긴다. */
    fun collapseRepeats(text: String): String {
        val parts = Regex("""[^.?!\n]+[.?!]?""").findAll(text).map { it.value.trim() }.filter { it.isNotEmpty() }.toList()
        if (parts.size < 3) return text
        val out = mutableListOf<String>()
        var run = 0
        for (p in parts) {
            if (out.isNotEmpty() && out.last() == p) { run++; if (run >= 2) continue } else run = 0
            out += p
        }
        // 2번 연속까지는 실제 발화일 수 있어 남기되, 3번째부터는 버린다
        return out.joinToString(" ")
    }

    /**
     * Whisper가 무음·잡음 구간에 지어내는 것으로 알려진 문장(유튜브 자막 학습 흔적). 결과 **전체가** 이런 문장일 때만 버린다
     * — 회의 중 실제로 "구독", "감사합니다"라고 말한 것은 지우지 않는다.
     */
    private val ASR_HALLUCINATIONS = listOf(
        Regex("""^(다음 영상(에서 만나요)?|시청해\s?주셔서 감사합니다|구독과 좋아요(.*부탁드립니다)?|MBC 뉴스.*|자막 제공.*|한글자막.*)[.!]?$"""),
    )

    fun isAsrHallucination(text: String): Boolean {
        val t = text.trim()
        return isSilence(t) || ASR_HALLUCINATIONS.any { it.matches(t) }
    }

    fun isSilence(text: String): Boolean {
        val t = text.trim()
        return t.isEmpty() || t == SILENCE_MARK || t.trim('(', ')', '.', ' ') == "무음"
    }

    /** 글자 오류율(공백 제외). 정확도 측정용. */
    fun cer(reference: String, hypothesis: String): Double {
        val r = reference.filterNot { it.isWhitespace() || it in ".,?!·" }
        val h = hypothesis.filterNot { it.isWhitespace() || it in ".,?!·" }
        if (r.isEmpty()) return if (h.isEmpty()) 0.0 else 1.0
        var prev = IntArray(h.length + 1) { it }
        for (i in 1..r.length) {
            val cur = IntArray(h.length + 1)
            cur[0] = i
            for (j in 1..h.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (r[i - 1] == h[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[h.length].toDouble() / r.length
    }
}
