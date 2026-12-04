package com.isroot.meetingminutes.minutes

import com.isroot.lmbridge.LMBridgeClient
import com.isroot.lmbridge.models.ChatConfig
import com.isroot.lmbridge.models.GenerationChunk
import com.isroot.lmbridge.models.Sampler
import com.isroot.meetingminutes.engine.Budget
import kotlinx.coroutines.flow.Flow

/**
 * Gemma 4 호출 모음(텍스트 전용: 교정·용어집·회의록). 전사는 Whisper가 한다([com.isroot.meetingminutes.engine.SpeechEngine]).
 * 모든 호출은 [LMBridgeClient.generate]의 독립 임시 세션이라 서로 문맥이 섞이지 않는다.
 */
class MinutesGenerator(private val client: LMBridgeClient, private val budget: Budget) {

    /** 다음 구간까지 들은 뒤 이전 구간을 교정한다. 교정이 의심스러우면 원문을 돌려준다. */
    suspend fun revise(before: String, target: String, after: String, glossary: Collection<String>): String {
        if (target.isBlank()) return target
        val out = collectText(
            client.generate(
                MinutesPrompts.reviseUser(before, target, after, glossary),
                ChatConfig(systemInstruction = MinutesPrompts.REVISE_SYSTEM, sampler = GREEDY, maxOutputTokens = 512),
            ),
        ).let(MinutesPrompts::stripCodeFence).let(MinutesPrompts::sanitizeTranscript)
        return if (MinutesPrompts.acceptRevision(target, out)) out else target
    }

    suspend fun extractGlossary(text: String): List<String> =
        MinutesPrompts.parseGlossary(
            collectText(
                client.generate(
                    MinutesPrompts.glossaryUser(text),
                    ChatConfig(systemInstruction = MinutesPrompts.GLOSSARY_SYSTEM, sampler = GREEDY, maxOutputTokens = 128),
                ),
            ),
        )

    /**
     * 녹취록과 양식으로 회의록 Markdown을 생성한다.
     * - 녹취가 [Budget.directLimitChars] 이하: 한 번에 작성.
     * - 그보다 길면: 묶음 추출 → 코드로 정리 → 양식 항목별 작성([writeByExtraction]). 예전의 "메모로 반복 요약"은
     *   메모가 줄지 않아 KV를 넘겨 실패했다(SM-A426N, 2026-12-04).
     * @param onStep 진행 문구(예: "회의 내용 정리 중… (3/7)"). 없으면 [onCondense]로 묶음 진행만 알린다.
     */
    suspend fun writeMinutes(
        transcript: String,
        template: String,
        meetingInfo: String,
        hasSpeakerLabels: Boolean,
        speakerLabels: List<String> = emptyList(),
        onCondense: (done: Int, total: Int) -> Unit,
        onToken: (String) -> Unit,
        onStep: ((String) -> Unit)? = null,
    ): String {
        require(transcript.isNotBlank()) { "녹취록이 비어 있습니다(녹음에서 말소리를 찾지 못함)." }
        if (transcript.length > budget.directLimitChars) {
            return writeByExtraction(transcript, template, meetingInfo, onCondense, onToken, onStep)
        }
        val user = MinutesPrompts.minutesUser(template, meetingInfo, transcript, false, hasSpeakerLabels, speakerLabels)
        checkFits(MinutesPrompts.MINUTES_SYSTEM, user, budget.outputTokens, "회의록 작성")
        val out = StringBuilder()
        client.generate(
            user,
            ChatConfig(systemInstruction = MinutesPrompts.MINUTES_SYSTEM, sampler = WRITE, maxOutputTokens = budget.outputTokens),
        ).collect { chunk ->
            when (chunk) {
                is GenerationChunk.Token -> { out.append(chunk.text); onToken(out.toString()) }
                is GenerationChunk.Error -> throw chunk.error
                else -> Unit
            }
        }
        return MinutesPrompts.stripCodeFence(out.toString())
    }

    /** 통계(측정용): 마지막 [writeByExtraction]의 호출 수와 가장 큰 추정 입력 토큰. */
    var lastCalls = 0; private set
    var lastMaxInputTokens = 0; private set

    private fun checkFits(system: String, user: String, maxOut: Int, what: String) {
        val input = MinutesExtract.estimateTokens(system + user)
        lastMaxInputTokens = maxOf(lastMaxInputTokens, input)
        check(input + maxOut <= budget.maxNumTokens - 32) {
            "$what 입력이 이 기기의 한도를 넘습니다(약 ${input + maxOut}토큰 > ${budget.maxNumTokens}). 녹취를 나눠 다시 시도하세요."
        }
    }

    private suspend fun call(system: String, user: String, maxOut: Int, sampler: Sampler, what: String): String {
        checkFits(system, user, maxOut, what)
        lastCalls++
        return collectText(client.generate(user, ChatConfig(systemInstruction = system, sampler = sampler, maxOutputTokens = maxOut)))
    }

    private suspend fun writeByExtraction(
        transcript: String,
        template: String,
        meetingInfo: String,
        onCondense: (Int, Int) -> Unit,
        onToken: (String) -> Unit,
        onStep: ((String) -> Unit)?,
    ): String {
        lastCalls = 0; lastMaxInputTokens = 0
        val X = MinutesExtract
        // 1) 묶음 추출. 묶음 크기는 한 번에 넣는 상한의 70%(최대 3,000자): 추출 지시문·출력 몫을 더해도 KV 안에 든다.
        val utts = X.parseTranscript(transcript)
        val batches = X.batches(utts, (budget.directLimitChars * 7 / 10).coerceIn(600, 3000))
        val items = ArrayList<MinutesExtract.Item>()
        val known = LinkedHashSet<String>()
        var lastTopic: String? = null
        batches.forEachIndexed { i, b ->
            onStep?.invoke("회의 내용 정리 중… (${i + 1}/${batches.size})") ?: onCondense(i, batches.size)
            val raw = call(X.EXTRACT_SYSTEM, X.extractUser(b, known), X.extractMaxOutputTokens(b.size), GREEDY, "회의 내용 정리")
            val got = X.assignTopics(X.parseExtraction(raw), lastTopic)
            got.filter { it.kind == MinutesExtract.Kind.TOPIC }.forEach { known += it.text }
            got.lastOrNull { it.kind != MinutesExtract.Kind.TOPIC }?.let { lastTopic = it.topic }
            items += got
        }
        val d0 = X.organize(items)
        check(d0.topics.isNotEmpty()) { "녹취에서 회의록에 쓸 내용을 찾지 못했습니다." }
        // 결정·할 일·일정은 받아쓰기 오류가 그대로 남기 쉬워 한 번 다듬는다(뜻이 안 되면 버림).
        val d = if (d0.decisions.size + d0.todos.size + d0.schedules.size == 0) d0 else {
            onStep?.invoke("회의록 작성 중… (결정·할 일 정리)")
            X.parseTidy(call(X.WRITE_SYSTEM, X.tidyUser(d0), 500, GREEDY, "결정·할 일 정리"), d0)
        }

        // 2) 양식 항목별 작성
        val parts = X.splitTemplate(template)
        if (parts.sections.isEmpty()) return writeWhole(template, meetingInfo, d, onToken, onStep)
        onStep?.invoke("회의록 작성 중… (개요)")
        val (name, purpose) = X.parseOverview(call(X.WRITE_SYSTEM, X.overviewUser(d), 160, WRITE, "회의 개요"))
        val head = parts.head.replace(Regex("""\{\{\s*회의명[^}]*\}\}"""), name ?: "확인 필요")
        val sb = StringBuilder(X.fillLeftovers(head)).append("\n\n")
        val discussionTotal = d.topics.size
        for (sec in parts.sections) {
            val body = when (sec.role) {
                MinutesExtract.Role.PURPOSE -> purpose ?: "확인 필요"
                MinutesExtract.Role.AGENDA -> d.topics.mapIndexed { i, g -> "${i + 1}. ${g.name}" }.joinToString("\n")
                MinutesExtract.Role.DISCUSSION -> d.topics.mapIndexed { i, g ->
                    onStep?.invoke("회의록 작성 중… (논의 내용 ${i + 1}/$discussionTotal)")
                    "### ${g.name}\n" + discussion(g)
                }.joinToString("\n\n")
                MinutesExtract.Role.DECISIONS -> X.bulletsOf(d.decisions, "확인 필요")
                MinutesExtract.Role.ACTIONS -> X.actionTable(sec.body, d.todos)
                MinutesExtract.Role.NEXT -> X.bulletsOf(d.schedules, "미정")
                MinutesExtract.Role.OTHER -> other(sec, d)
            }
            sb.append(sec.heading).append('\n').append(body.trim()).append("\n\n")
            onToken(sb.toString().trim())
        }
        return sb.toString().trim()
    }

    /**
     * 주제 하나의 논의 요지. 항목이 많으면 [DISCUSSION_CHUNK]개씩 나눠 쓴다(한 번에 많이 넣으면 E2B가 목록을 그대로 옮기다 잘렸다).
     * 입력이 넘치면 조각을 더 작게 한다. 불릿이 안 나오면 뽑은 항목을 그대로 쓴다.
     */
    private suspend fun discussion(g: MinutesExtract.TopicGroup): String {
        val out = ArrayList<String>()
        for (part in g.items.chunked(DISCUSSION_CHUNK)) {
            var n = part.size
            while (n > 3 && MinutesExtract.estimateTokens(MinutesExtract.WRITE_SYSTEM + MinutesExtract.discussionUser(g.name, part.take(n))) + 500 > budget.maxNumTokens - 32) n -= 3
            val raw = call(MinutesExtract.WRITE_SYSTEM, MinutesExtract.discussionUser(g.name, part.take(n)), 500, WRITE, "논의 내용 작성")
            val b = MinutesExtract.bullets(raw)
            out += if (b.isNotEmpty()) b else part.map { MinutesExtract.itemLine(it) }
        }
        return out.distinct().joinToString("\n")
    }

    /** 역할을 알 수 없는 항목: 정리된 항목을 넣어 그 항목만 채운다. */
    private suspend fun other(sec: MinutesExtract.Section, d: MinutesExtract.Digest): String {
        val all = d.topics.flatMap { it.items }
        var n = all.size
        fun user(k: Int) = "아래 [양식 항목]을 [목록]의 내용으로 채워라. 목록에 없으면 \"확인 필요\"라고 쓴다. 항목 본문만 출력한다.\n\n" +
            "[양식 항목]\n${sec.heading}\n${sec.body}\n\n[목록]\n" + all.take(k).joinToString("\n") { MinutesExtract.itemLine(it, withTopic = true) }
        while (n > 5 && MinutesExtract.estimateTokens(MinutesExtract.WRITE_SYSTEM + user(n)) + 400 > budget.maxNumTokens - 32) n -= 5
        return MinutesPrompts.stripCodeFence(call(MinutesExtract.WRITE_SYSTEM, user(n), 400, WRITE, sec.heading))
    }

    /** 양식이 `## ` 제목으로 나뉘지 않을 때: 정리 결과를 한 번에 넣어 쓴다(넘치면 항목을 줄임). */
    private suspend fun writeWhole(template: String, meetingInfo: String, d: MinutesExtract.Digest, onToken: (String) -> Unit, onStep: ((String) -> Unit)?): String {
        onStep?.invoke("회의록 작성 중…")
        val all = d.topics.flatMap { it.items }
        var n = all.size
        fun user(k: Int) = MinutesPrompts.minutesUser(template, meetingInfo, all.take(k).joinToString("\n") { MinutesExtract.itemLine(it, withTopic = true) }, true)
        while (n > 5 && MinutesExtract.estimateTokens(MinutesPrompts.MINUTES_SYSTEM + user(n)) + budget.outputTokens > budget.maxNumTokens - 32) n -= 5
        val u = user(n)
        checkFits(MinutesPrompts.MINUTES_SYSTEM, u, budget.outputTokens, "회의록 작성")
        lastCalls++
        val out = StringBuilder()
        client.generate(u, ChatConfig(systemInstruction = MinutesPrompts.MINUTES_SYSTEM, sampler = WRITE, maxOutputTokens = budget.outputTokens)).collect { c ->
            when (c) {
                is GenerationChunk.Token -> { out.append(c.text); onToken(out.toString()) }
                is GenerationChunk.Error -> throw c.error
                else -> Unit
            }
        }
        return MinutesPrompts.stripCodeFence(out.toString())
    }

    private suspend fun collectText(flow: Flow<GenerationChunk>): String {
        val sb = StringBuilder()
        flow.collect { chunk ->
            when (chunk) {
                is GenerationChunk.Token -> sb.append(chunk.text)
                is GenerationChunk.Error -> throw chunk.error
                else -> Unit
            }
        }
        return sb.toString().trim()
    }

    private companion object {
        const val DISCUSSION_CHUNK = 12
        val GREEDY = Sampler(topK = 1, topP = 1.0, temperature = 0.0)
        val WRITE = Sampler(topK = 20, topP = 0.9, temperature = 0.3)
    }
}
