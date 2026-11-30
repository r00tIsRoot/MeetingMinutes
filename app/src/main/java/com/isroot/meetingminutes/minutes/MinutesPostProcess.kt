package com.isroot.meetingminutes.minutes

/**
 * 회의록 생성 전후의 결정적(코드) 처리. LLM이 틀리기 쉬운 부분을 앱이 맡는다(순수 로직, 단위 테스트 가능).
 *
 * 실측(S948N·E4B, 41분 회의)에서 본 깨짐: 날짜 "200000-11-19", 화자 라벨 "화2"/"2:", "초콜릿릿릿릿", "할 일 일".
 * - 앱이 아는 값(일시·참석자·회의명·녹음 길이)은 양식에 **미리 채우고**, 생성 후에도 표의 그 칸을 앱 값으로 되돌린다.
 * - 화자 라벨은 실제로 있는 화자(화자1~N, 실명) 중 하나로만 남긴다.
 * - 연속으로 반복된 글자·단어를 줄인다.
 */
object MinutesPostProcess {

    /** 표의 "| 키 | 값 |" 칸 또는 {{키…}} 자리를 채울 앱 값. 키는 양식에 쓰인 이름(회의명·일시·참석자 등). */
    data class KnownFields(val values: Map<String, String>)

    /** {{…}} 자리 중 [known] 키로 시작하는 것을 값으로 바꾼다. 예: {{일시}}, {{참석자 목록}}. */
    fun prefillTemplate(template: String, known: KnownFields): String =
        Regex("""\{\{\s*([^}]+?)\s*\}\}""").replace(template) { m ->
            val key = m.groupValues[1]
            known.values.entries.firstOrNull { key.startsWith(it.key) }?.value ?: m.value
        }

    fun process(md: String, known: KnownFields, speakerCount: Int): String {
        var t = restoreKnownRows(md, known)
        t = fixSpeakerLabels(t, speakerCount)
        t = collapseRepeats(t)
        t = dropBrokenTableLines(t)
        return t.trim() + "\n"
    }

    /** "| 일시 | 아무 값 |" 행의 값을 앱 값으로 되돌린다(LLM이 날짜를 깨뜨려도 표는 맞게). */
    fun restoreKnownRows(md: String, known: KnownFields): String = md.lines().joinToString("\n") { line ->
        val m = Regex("""^\s*\|\s*([^|]+?)\s*\|\s*([^|]*?)\s*\|\s*$""").find(line) ?: return@joinToString line
        val key = m.groupValues[1]
        val v = known.values[key] ?: return@joinToString line
        "| $key | $v |"
    }

    /**
     * 화자 라벨 정리. "화2:", "화자 2:", 줄 앞의 "- 2:"를 "화자2:"로 바꾼다. 없는 번호(예: 화자9인데 4명)는 건드리지 않는다.
     */
    fun fixSpeakerLabels(md: String, speakerCount: Int): String {
        if (speakerCount <= 0) return md
        fun ok(n: String) = n.toIntOrNull()?.let { it in 1..speakerCount } == true
        var t = Regex("""(?<![가-힣])화자?\s?(\d{1,2})(?=\s*[:：)])""").replace(md) { m ->
            if (ok(m.groupValues[1])) "화자${m.groupValues[1]}" else m.value
        }
        t = Regex("""(?m)^(\s*[-*]\s*)(\d{1,2})\s*:""").replace(t) { m ->
            if (ok(m.groupValues[2])) "${m.groupValues[1]}화자${m.groupValues[2]}:" else m.value
        }
        return t
    }

    /** "릿릿릿릿" → "릿", "할 일 일" → "할 일", "1111" 같은 숫자는 건드리지 않는다. */
    fun collapseRepeats(md: String): String {
        var t = Regex("""([가-힣])\1{2,}""").replace(md, "$1")
        // 바로 이어서 같은 한글 단어가 반복되면 하나만(표 구분선·숫자는 대상 아님)
        t = Regex("""(?<![가-힣])([가-힣]{1,6})(\s+\1)+(?![가-힣])""").replace(t, "$1")
        return t
    }

    /** 내용 없이 "|" 만 있는 줄, 머리글 없이 떠 있는 구분선 같은 깨진 표 줄을 지운다. */
    fun dropBrokenTableLines(md: String): String {
        val lines = md.lines()
        return lines.filterIndexed { i, l ->
            val s = l.trim()
            if (s == "|" || s.matches(Regex("""\|?\s*(-{3,}\s*\|\s*)*-{0,}\s*\|?""")) && s.contains("---")) {
                // 구분선은 바로 위가 표 머리글일 때만 남긴다
                val prev = lines.getOrNull(i - 1)?.trim().orEmpty()
                s != "|" && prev.startsWith("|") && prev.count { it == '|' } >= 3
            } else true
        }.joinToString("\n")
    }

    /** 파일 이름의 날짜(261119, 20261119, 2026-11-19 등)를 yyyy-MM-dd로. 없으면 null. */
    fun dateFromFileName(name: String): String? {
        Regex("""(20\d{2})[-_.]?(0[1-9]|1[0-2])[-_.]?([0-2]\d|3[01])""").find(name)?.let { m ->
            return "${m.groupValues[1]}-${m.groupValues[2]}-${m.groupValues[3]}"
        }
        Regex("""(?<!\d)(\d{2})(0[1-9]|1[0-2])([0-2]\d|3[01])(?!\d)""").find(name)?.let { m ->
            return "20${m.groupValues[1]}-${m.groupValues[2]}-${m.groupValues[3]}"
        }
        return null
    }
}
