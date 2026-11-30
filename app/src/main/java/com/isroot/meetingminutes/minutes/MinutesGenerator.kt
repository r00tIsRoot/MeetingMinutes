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

    /** 녹취록(필요 시 압축)과 양식으로 회의록 Markdown을 생성한다. */
    suspend fun writeMinutes(
        transcript: String,
        template: String,
        meetingInfo: String,
        hasSpeakerLabels: Boolean,
        speakerLabels: List<String> = emptyList(),
        onCondense: (done: Int, total: Int) -> Unit,
        onToken: (String) -> Unit,
    ): String {
        require(transcript.isNotBlank()) { "녹취록이 비어 있습니다(녹음에서 말소리를 찾지 못함)." }
        var material = transcript
        var isNotes = false
        var round = 0
        while (material.length > budget.directLimitChars && round < 3) {
            round++
            val parts = MinutesPrompts.splitByChars(material, budget.blockChars)
            material = parts.mapIndexed { i, part ->
                onCondense(i, parts.size)
                collectText(client.generate(
                    MinutesPrompts.notesUser(part, i + 1, parts.size),
                    ChatConfig(systemInstruction = MinutesPrompts.NOTES_SYSTEM, sampler = WRITE, maxOutputTokens = 768),
                )).trim()
            }.joinToString("\n\n")
            isNotes = true
        }
        val out = StringBuilder()
        client.generate(
            MinutesPrompts.minutesUser(template, meetingInfo, material, isNotes, hasSpeakerLabels, speakerLabels),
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
        val GREEDY = Sampler(topK = 1, topP = 1.0, temperature = 0.0)
        val WRITE = Sampler(topK = 20, topP = 0.9, temperature = 0.3)
    }
}
