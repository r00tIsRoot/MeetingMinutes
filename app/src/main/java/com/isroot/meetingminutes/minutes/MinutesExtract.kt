package com.isroot.meetingminutes.minutes

/**
 * 저사양(KV가 작은) 기기용 회의록 작성의 순수 로직: 묶음 추출 → 코드로 정리 → 양식 항목별 작성.
 *
 * 배경(2026-12-04, SM-A426N): 녹취를 메모로 반복 요약하는 방식은 메모가 줄지 않아(8,483→7,947자, 3회차·21회 호출)
 * 결국 최종 입력이 KV 4,096을 넘어 실패했다. 대신 묶음마다 반론·결정·할 일 등을 짧게 "뽑고"(맥 시험: 정답 사건 12개 중 E2B 9개),
 * 코드로 주제별로 모은 뒤 양식 항목마다 필요한 것만 넣어 쓴다. 어떤 호출도 입력 한도를 넘지 않게 호출 전에 검사한다.
 */
object MinutesExtract {

    data class Utterance(val id: Int, val time: String, val speaker: String?, val text: String)

    enum class Kind(val label: String) { TOPIC("주제"), POINT("요지"), OBJECTION("반론"), DECISION("결정"), TODO("할일"), SCHEDULE("일정"), PROPOSAL("제안") }

    data class Item(val kind: Kind, val uttId: Int?, val speaker: String?, val text: String, val topic: String = "")

    data class TopicGroup(val name: String, val firstUtt: Int, val items: List<Item>)

    data class Digest(
        val topics: List<TopicGroup>,
        val decisions: List<Item>,
        val todos: List<Item>,
        val schedules: List<Item>,
        val objections: List<Item>,
    )

    // ── 녹취 ──────────────────────────────────────────────────────────────

    private val LINE = Regex("""^\[([\d:]+)]\s*(?:(화자\d+|화자\?):\s*)?(.*)$""")

    /** "[mm:ss] 화자N: 내용" 줄을 발언으로. 형식이 다른 줄은 앞 발언에 붙인다. 번호는 1부터. */
    fun parseTranscript(md: String): List<Utterance> {
        val out = ArrayList<Utterance>()
        for (raw in md.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val m = LINE.find(line)
            if (m != null) out += Utterance(out.size + 1, m.groupValues[1], m.groupValues[2].ifEmpty { null }, m.groupValues[3].trim())
            else if (out.isNotEmpty()) out[out.size - 1] = out.last().let { it.copy(text = it.text + " " + line) }
            else out += Utterance(1, "", null, line)
        }
        return out.filter { it.text.isNotBlank() }
    }

    /** 발언을 자르지 않고 글자 수 합이 [maxChars] 이하가 되게 묶는다. 혼자 넘는 발언은 [maxChars]로 잘라 단독 묶음. */
    fun batches(utts: List<Utterance>, maxChars: Int): List<List<Utterance>> {
        val out = ArrayList<List<Utterance>>()
        var cur = ArrayList<Utterance>()
        var len = 0
        for (u0 in utts) {
            val u = if (u0.text.length > maxChars) u0.copy(text = u0.text.take(maxChars)) else u0
            if (cur.isNotEmpty() && len + u.text.length > maxChars) { out += cur; cur = ArrayList(); len = 0 }
            cur += u; len += u.text.length
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    // ── 1) 묶음 추출 ──────────────────────────────────────────────────────

    const val EXTRACT_SYSTEM = "너는 회의 녹취에서 회의록 재료를 뽑는 도구다. 지정한 형식으로만 답하고 다른 말은 쓰지 않는다."

    fun extractUser(batch: List<Utterance>, knownTopics: Collection<String>): String = buildString {
        append("아래 [발언]은 회의 녹취의 일부다. 음성 인식 오류가 섞여 있으니 뜻을 짐작해 읽어라.\n")
        append("이 부분에서 다음을 빠짐없이 찾아 한 줄에 하나씩 `종류|발언번호|화자|내용` 형식으로 써라. 내용은 25자 안팎으로 요약한다.\n")
        append("- 주제: 맨 앞에 반드시 1~3줄. 이 부분에서 다룬 큰 화제와 그 화제가 시작된 발언번호. [기존 주제]와 같은 화제면 같은 이름을 다시 쓴다\n")
        append("- 요지: 핵심 사실·수치·현황·설명\n")
        append("- 반론: 앞의 제안·계획·가설에 대한 의문, 반대, 문제 제기, 걱정, 피드백\n")
        append("- 결정: 정해진 것 · 할일: 누가 해야 할 작업 · 일정: 날짜·시간·회의 일정\n")
        append("- 제안: 새 아이디어나 방법\n")
        append("U${batch.first().id}부터 U${batch.last().id}까지 모든 발언을 차례로 끝까지 확인한다. 앞부분만 보고 멈추지 않는다. 숫자·이유·결론은 요지로 남긴다.\n")
        append("해당하는 것이 없으면 그 종류는 쓰지 않는다. 다른 말은 쓰지 않는다.\n\n")
        append("예시)\n주제|U1|-|출시 일정\n주제|U3|-|결제 오류\n요지|U2|화자1|결제 실패율 3%로 증가\n일정|U1|화자1|다음 주 금요일 배포\n반론|U3|화자2|결제 오류 원인을 모른 채 배포는 위험\n할일|U4|화자1|화자3이 결제 로그 확인\n\n")
        append("[기존 주제] ").append(if (knownTopics.isEmpty()) "(없음)" else knownTopics.joinToString("; ")).append("\n\n[발언]\n")
        batch.forEach { append("U${it.id}|${it.speaker ?: "-"}|${it.text}\n") }
    }

    /** 묶음 발언 수에 맞춘 출력 상한(항목이 25자 안팎이라 발언당 약 30토큰이면 충분). */
    fun extractMaxOutputTokens(batchSize: Int): Int = (80 + 30 * batchSize).coerceAtMost(700)

    private val KIND_ALIASES = mapOf(
        "주제" to Kind.TOPIC, "화제" to Kind.TOPIC,
        "요지" to Kind.POINT, "내용" to Kind.POINT, "설명" to Kind.POINT, "사실" to Kind.POINT,
        "반론" to Kind.OBJECTION, "반론/우려" to Kind.OBJECTION, "우려" to Kind.OBJECTION, "피드백" to Kind.OBJECTION, "문제" to Kind.OBJECTION,
        "결정" to Kind.DECISION, "결정사항" to Kind.DECISION,
        "할일" to Kind.TODO, "할 일" to Kind.TODO, "작업" to Kind.TODO, "액션" to Kind.TODO,
        "일정" to Kind.SCHEDULE,
        "제안" to Kind.PROPOSAL, "아이디어" to Kind.PROPOSAL,
    )
    private val KIND_BY_KEY = KIND_ALIASES.mapKeys { it.key.replace(" ", "") }
    // "종류"는 모델이 형식 머리말을 따라 쓴 것 — 나누기만 하고 버린다
    private val KIND_START = Regex("""(?=(주제|화제|요지|내용|설명|사실|반론/우려|반론|우려|피드백|결정사항|결정|할 일|할일|작업|일정|제안|종류)\s*\|\s*[Uu]?\d)""")

    /**
     * 모델 출력 → 항목. 관대하게 읽는다:
     * - 줄바꿈이 빠져 "…모색종류|U14|…"처럼 붙은 항목을 종류 이름 앞에서 나눈다.
     * - 화자 칸이 빠진 3칸 줄(`반론|U31|내용`)도 받는다.
     * - 알 수 없는 종류("종류" 등), 내용 2자 이하, "-"는 버린다.
     */
    fun parseExtraction(raw: String): List<Item> {
        val out = ArrayList<Item>()
        for (line0 in raw.lines()) {
            val line1 = line0.trim().trim('`').removePrefix("- ").trim()
            if (line1.isEmpty()) continue
            for (piece in line1.split(KIND_START).map { it.trim() }.filter { it.isNotEmpty() }) {
                val f = piece.split('|').map { it.trim() }
                if (f.size < 3) continue
                val kind = KIND_BY_KEY[f[0].replace(" ", "")] ?: continue
                val id = f[1].removePrefix("U").removePrefix("u").trim().toIntOrNull()
                val (speaker, text) = when {
                    f.size >= 4 -> f[2] to f.subList(3, f.size).joinToString(" ").trim()
                    else -> null to f[2]
                }
                val sp = speaker?.takeIf { Regex("""화자\d+""").matches(it) }
                if (text.length <= 2 || text == "-") continue
                out += Item(kind, id, sp, text)
            }
        }
        return out
    }

    /** 주제 항목이 아닌 것에 주제를 붙인다: 같은 묶음에서 발언번호가 가장 가까운 앞 주제, 없으면 묶음 첫 주제, 그것도 없으면 [fallback]. */
    fun assignTopics(items: List<Item>, fallback: String?): List<Item> {
        val topics = items.filter { it.kind == Kind.TOPIC }.sortedBy { it.uttId ?: Int.MAX_VALUE }
        return items.filter { it.kind != Kind.TOPIC }.map { item ->
            val t = topics.lastOrNull { (it.uttId ?: 0) <= (item.uttId ?: Int.MAX_VALUE) } ?: topics.firstOrNull()
            item.copy(topic = t?.text ?: fallback ?: "기타")
        } + topics.map { it.copy(topic = it.text) }
    }

    // ── 2) 정리(코드) ─────────────────────────────────────────────────────

    fun topicKey(name: String): String = name.replace(Regex("""[\s·,./()\-]"""), "").replace("및", "").lowercase()

    /**
     * 항목을 주제별로 모은다.
     * - 이름이 같거나(공백·문장부호 무시) 한쪽이 다른 쪽을 포함하면 같은 주제(처음 나온 이름 사용)
     * - 주제 항목만 있고 내용 항목이 없는 주제는 버린다
     * - [maxTopics]를 넘으면 항목이 가장 적은 주제를 바로 앞 주제에 합친다
     */
    fun organize(items: List<Item>, maxTopics: Int = 8): Digest {
        val canon = LinkedHashMap<String, String>() // key → 대표 이름
        fun canonical(name: String): String {
            val k = topicKey(name)
            canon[k]?.let { return it }
            canon.entries.firstOrNull { (ek, _) -> k.length >= 3 && ek.length >= 3 && (ek.contains(k) || k.contains(ek)) }?.let { canon[k] = it.value; return it.value }
            canon[k] = name; return name
        }
        val content = items.filter { it.kind != Kind.TOPIC }.map { it.copy(topic = canonical(it.topic)) }
        val firstUtt = HashMap<String, Int>()
        content.forEach { firstUtt.merge(it.topic, it.uttId ?: Int.MAX_VALUE, ::minOf) }
        var groups = content.groupBy { it.topic }.map { (n, its) -> TopicGroup(n, firstUtt[n] ?: Int.MAX_VALUE, dedupe(its)) }
            .sortedBy { it.firstUtt }.toMutableList()
        while (groups.size > maxTopics) {
            val i = groups.indices.minBy { groups[it].items.size }
            val target = if (i > 0) i - 1 else 1
            groups[target] = groups[target].let { it.copy(items = dedupe(it.items + groups[i].items)) }
            groups.removeAt(i)
        }
        fun of(k: Kind) = dedupe(content.filter { it.kind == k }).sortedBy { it.uttId ?: Int.MAX_VALUE }
        return Digest(groups, of(Kind.DECISION), of(Kind.TODO), of(Kind.SCHEDULE), of(Kind.OBJECTION))
    }

    /** 같은 내용(공백 무시) 중복 제거. */
    fun dedupe(items: List<Item>): List<Item> {
        val seen = HashSet<String>()
        return items.filter { seen.add(it.kind.name + it.text.replace(" ", "")) }
    }

    // ── 3) 양식 항목별 작성 ───────────────────────────────────────────────

    enum class Role { PURPOSE, AGENDA, DISCUSSION, DECISIONS, ACTIONS, NEXT, OTHER }

    data class Section(val heading: String, val body: String, val role: Role)

    /** 양식을 `## ` 제목으로 나눈다. 첫 제목 앞(제목·표)은 [head]. 제목이 없으면 sections가 비어 있다. */
    data class TemplateParts(val head: String, val sections: List<Section>)

    fun splitTemplate(template: String): TemplateParts {
        val lines = template.trimEnd().lines()
        val head = StringBuilder()
        val sections = ArrayList<Section>()
        var heading: String? = null
        val body = StringBuilder()
        fun flush() { heading?.let { sections += Section(it, body.toString().trim('\n'), roleOf(it)) }; body.clear() }
        for (l in lines) {
            if (l.startsWith("## ")) { flush(); heading = l.trim() }
            else if (heading == null) head.append(l).append('\n')
            else body.append(l).append('\n')
        }
        flush()
        return TemplateParts(head.toString().trim('\n'), sections)
    }

    fun roleOf(heading: String): Role {
        val h = heading.lowercase()
        return when {
            "목적" in h || "개요" in h -> Role.PURPOSE
            "안건" in h || "의제" in h -> Role.AGENDA
            "논의" in h || "내용" in h -> Role.DISCUSSION
            "결정" in h -> Role.DECISIONS
            "액션" in h || "할 일" in h || "action" in h || "todo" in h -> Role.ACTIONS
            "차기" in h || "다음 회의" in h || "향후" in h -> Role.NEXT
            else -> Role.OTHER
        }
    }

    /** 한국어 녹취 약 1.5자/토큰(Budget 가정). 지시문·양식에 영문·기호가 섞이면 더 촘촘해 보수적으로 1.3. */
    fun estimateTokens(text: String): Int = (text.length / 1.3).toInt() + 16

    fun itemLine(it: Item, withTopic: Boolean = false): String = buildString {
        append("- [").append(it.kind.label).append("] ")
        if (withTopic && it.topic.isNotBlank()) append("(").append(it.topic).append(") ")
        append(it.text)
        it.speaker?.let { s -> append(" (").append(s).append(")") }
    }

    const val WRITE_SYSTEM = "너는 회의록 작성자다. 주어진 목록에 있는 내용만 쓰고 지어내지 않는다. 요청한 형식으로만 답한다."

    fun overviewUser(d: Digest): String = buildString {
        append("아래는 한 회의에서 다룬 주제와 주요 내용이다(음성 인식 오류 포함).\n")
        append("다음 두 줄만 써라.\n회의명: (15자 안팎)\n목적: (1~2문장)\n\n")
        d.topics.forEach { g ->
            append("[").append(g.name).append("] ")
            append(g.items.filter { it.kind == Kind.PROPOSAL || it.kind == Kind.DECISION }.take(3).joinToString("; ") { it.text })
            append('\n')
        }
    }

    fun parseOverview(raw: String): Pair<String?, String?> {
        val name = raw.lines().firstOrNull { it.trim().startsWith("회의명") }?.substringAfter(':')?.trim()?.trim('*', ' ')
        val purpose = raw.lines().firstOrNull { it.trim().startsWith("목적") }?.substringAfter(':')?.trim()?.trim('*', ' ')
        return name?.takeIf { it.length >= 2 } to purpose?.takeIf { it.length >= 4 }
    }

    fun discussionUser(g: TopicGroup, maxItems: Int = 30): String = discussionUser(g.name, g.items.take(maxItems))

    fun discussionUser(topic: String, items: List<Item>): String = buildString {
        append("아래는 회의에서 '").append(topic).append("' 주제로 나온 내용을 뽑은 목록이다(음성 인식 오류 포함).\n")
        append("이 주제의 논의 요지를 회의록용 불릿 3~6개로 써라. 목록을 한 줄씩 옮기지 말고 비슷한 것을 묶어 요약한다.\n")
        append("- 뜻이 통하지 않는 항목은 버린다.\n")
        append("- 목록에 있는 내용만 쓴다. 결정되지 않은 것을 결정된 것처럼 쓰지 않는다.\n")
        append("- [반론]은 \"반론:\" 또는 \"우려:\"로 시작하는 불릿으로 반드시 남긴다.\n")
        append("- 발언자는 화자N 그대로 쓰고 실명을 지어내지 않는다.\n")
        append("- `- `로 시작하는 불릿만 출력한다.\n\n[목록]\n")
        items.forEach { append(itemLine(it)).append('\n') }
    }

    /** 결정·할 일·일정 목록 다듬기: 뜻이 통하게 고치고, 받아쓰기 오류로 뜻이 안 되는 항목은 버린다. */
    fun tidyUser(d: Digest): String = buildString {
        append("아래는 회의에서 뽑은 결정·할일·일정 목록이다(음성 인식 오류 포함).\n")
        append("각 줄을 뜻이 통하는 회의록 문장(30자 안팎)으로 다듬어 같은 형식 `종류|내용` 으로 다시 써라.\n")
        append("- 뜻이 통하지 않거나 같은 내용이 겹치면 버린다. 없는 내용을 만들지 않는다. 다른 말은 쓰지 않는다.\n\n")
        (d.decisions + d.todos + d.schedules).forEach { append(it.kind.label).append('|').append(it.text).append('\n') }
    }

    /** [tidyUser] 출력 → 종류별 목록. 비면 원래 목록을 쓴다. */
    fun parseTidy(raw: String, original: Digest): Digest {
        val got = raw.lines().mapNotNull { l ->
            val f = l.trim().trim('`').removePrefix("- ").split('|').map { it.trim() }
            if (f.size < 2) return@mapNotNull null
            val k = KIND_BY_KEY[f[0].replace(" ", "")] ?: return@mapNotNull null
            if (k !in setOf(Kind.DECISION, Kind.TODO, Kind.SCHEDULE) || f[1].length <= 2) null else Item(k, null, null, f[1])
        }
        if (got.isEmpty()) return original
        return original.copy(
            decisions = dedupe(got.filter { it.kind == Kind.DECISION }),
            todos = dedupe(got.filter { it.kind == Kind.TODO }),
            schedules = dedupe(got.filter { it.kind == Kind.SCHEDULE }),
        )
    }

    /** 모델 출력에서 불릿 줄만 남긴다. */
    fun bullets(raw: String): List<String> =
        MinutesPrompts.stripCodeFence(raw).lines().map { it.trim() }
            .filter { it.startsWith("- ") || it.startsWith("* ") || it.startsWith("• ") }
            .map { "- " + it.drop(2).trim().replace(Regex("""^\[(반론|우려)]\s*"""), "우려: ").replace(Regex("""^\[[^\]]{1,4}]\s*"""), "") }
            .filter { it.drop(2).isNotBlank() }.distinct()

    fun bulletsOf(items: List<Item>, empty: String): String =
        if (items.isEmpty()) "- $empty" else items.joinToString("\n") { "- " + it.text + (it.speaker?.let { s -> " ($s)" } ?: "") }

    /** 액션 아이템 표: 양식의 표 머리(앞 두 줄)를 유지하고 행을 채운다. 담당자·기한은 내용에 없으면 "확인 필요". */
    fun actionTable(templateBody: String, todos: List<Item>): String {
        val tableLines = templateBody.lines().filter { it.trim().startsWith("|") }
        val header = tableLines.take(2)
        if (header.size < 2) return bulletsOf(todos, "확인 필요")
        val cols = header[0].trim().trim('|').split('|').size
        val rows = if (todos.isEmpty()) listOf(List(cols) { if (it == 1) "없음" else "-" })
        else todos.map { t ->
            val who = Regex("""화자\d+""").find(t.text)?.value ?: "확인 필요"
            val due = Regex("""(\d+월\s*\d+일|\d+일까지|오늘|내일|이번 ?주|다음 ?주|오전 ?\d+시|오후 ?\d+시)""").find(t.text)?.value ?: "확인 필요"
            when (cols) { 3 -> listOf(who, t.text, due); 2 -> listOf(who, t.text); else -> List(cols) { i -> if (i == 1) t.text else if (i == 0) who else "확인 필요" } }
        }
        return (header + rows.map { r -> "| " + r.joinToString(" | ") + " |" }).joinToString("\n")
    }

    /** 남은 {{...}} 자리를 "확인 필요"로 바꾼다. */
    fun fillLeftovers(text: String): String = Regex("""\{\{[^}]*\}\}""").replace(text, "확인 필요")
}
