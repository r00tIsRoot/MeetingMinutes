package com.isroot.meetingminutes.session

import com.isroot.meetingminutes.audio.Wav
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

enum class SessionSource { MIC, FILE }

enum class SessionState { RECORDING, PROCESSING, WRITING, DONE, FAILED }

data class SessionMeta(
    val id: String,
    val createdAt: Long,
    val source: SessionSource,
    val audioName: String,
    val meetingInfo: String,
    val template: String,
    val diarize: Boolean,
    val revise: Boolean,
    val state: SessionState,
    /** 녹음(또는 파일 디코드)이 끝나 더 이상 대기열에 추가될 구간이 없는지. */
    val inputDone: Boolean,
    val durationMs: Long,
    val error: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("createdAt", createdAt).put("source", source.name)
        .put("audioName", audioName).put("meetingInfo", meetingInfo).put("template", template)
        .put("diarize", diarize).put("revise", revise).put("state", state.name)
        .put("inputDone", inputDone).put("durationMs", durationMs).put("error", error ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject) = SessionMeta(
            id = o.getString("id"), createdAt = o.getLong("createdAt"),
            source = SessionSource.valueOf(o.getString("source")),
            audioName = o.optString("audioName"), meetingInfo = o.optString("meetingInfo"),
            template = o.optString("template"), diarize = o.optBoolean("diarize"), revise = o.optBoolean("revise"),
            state = SessionState.valueOf(o.getString("state")), inputDone = o.optBoolean("inputDone"),
            durationMs = o.optLong("durationMs"), error = if (o.isNull("error")) null else o.optString("error"),
        )
    }
}

/** 대기열에 있는(아직 전사 안 된) 구간. */
data class QueuedUnit(val index: Int, val wav: File, val startMs: Long, val endMs: Long, val speaker: Int?, val embedding: FloatArray?)

/** 전사가 끝난 구간. */
data class TranscriptEntry(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val speaker: Int?,
    val raw: String,
    val text: String,
    val embedding: FloatArray?,
    val revised: Boolean = false,
)

/**
 * 회의 1건의 디스크 상태. 앱이 중간에 종료돼도 여기서 이어서 처리한다.
 *
 * ```
 * sessions/<id>/
 *   meta.json            상태
 *   full.wav             전체 녹음(마이크 세션)
 *   queue/u_000001.wav   전사 대기 구간 (+ .json 메타). 전사 결과가 기록된 뒤에 삭제된다.
 *   transcript.jsonl     전사 결과(추가 전용 로그: 구간 기록 + 교정 기록)
 *   minutes.md           완성된 회의록
 * ```
 */
class MeetingSession(val dir: File) {
    val id: String get() = dir.name
    val metaFile = File(dir, "meta.json")
    val fullAudio = File(dir, "full.wav")
    val queueDir = File(dir, "queue")
    val transcriptFile = File(dir, "transcript.jsonl")
    val minutesFile = File(dir, "minutes.md")
    val transcriptMd = File(dir, "transcript.md")

    init { queueDir.mkdirs() }

    @Synchronized fun readMeta(): SessionMeta = SessionMeta.fromJson(JSONObject(metaFile.readText()))

    @Synchronized fun writeMeta(meta: SessionMeta) = atomicWrite(metaFile, meta.toJson().toString(2))

    @Synchronized fun updateMeta(block: (SessionMeta) -> SessionMeta): SessionMeta =
        block(readMeta()).also(::writeMeta)

    // ── 대기열 ─────────────────────────────────────────────────────────────

    /** 구간을 대기열에 넣는다. 메타(.json)를 먼저, 오디오(.wav)를 나중에 원자적으로 만든다. */
    fun enqueue(index: Int, samples: FloatArray, startMs: Long, endMs: Long, speaker: Int?, embedding: FloatArray?) {
        val base = "u_%06d".format(index)
        val json = JSONObject().put("index", index).put("startMs", startMs).put("endMs", endMs)
            .put("speaker", speaker ?: JSONObject.NULL).put("embedding", embedding.toJsonOrNull())
        atomicWrite(File(queueDir, "$base.json"), json.toString())
        val tmp = File(queueDir, "$base.wav.tmp")
        val shorts = ShortArray(samples.size) { (samples[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }
        Wav.write(tmp, shorts, shorts.size, 16_000)
        tmp.renameTo(File(queueDir, "$base.wav"))
    }

    fun pendingUnits(): List<QueuedUnit> =
        (queueDir.listFiles { f -> f.name.endsWith(".wav") } ?: emptyArray())
            .mapNotNull { wav ->
                val meta = File(queueDir, wav.name.removeSuffix(".wav") + ".json")
                if (!meta.isFile) return@mapNotNull null
                val o = JSONObject(meta.readText())
                QueuedUnit(
                    o.getInt("index"), wav, o.getLong("startMs"), o.getLong("endMs"),
                    if (o.isNull("speaker")) null else o.getInt("speaker"),
                    o.optJSONArray("embedding")?.toFloatArray(),
                )
            }
            .sortedBy { it.index }

    fun removeFromQueue(unit: QueuedUnit) {
        unit.wav.delete()
        File(queueDir, unit.wav.name.removeSuffix(".wav") + ".json").delete()
    }

    /** 다음에 쓸 구간 번호(재개 시에도 겹치지 않게). */
    fun nextIndex(): Int = maxOf(
        pendingUnits().maxOfOrNull { it.index } ?: 0,
        readTranscript().maxOfOrNull { it.index } ?: 0,
    ) + 1

    // ── 전사 로그 ──────────────────────────────────────────────────────────

    @Synchronized fun appendTranscript(e: TranscriptEntry) = appendLine(
        JSONObject().put("t", "u").put("i", e.index).put("s", e.startMs).put("e", e.endMs)
            .put("sp", e.speaker ?: JSONObject.NULL).put("raw", e.raw).put("text", e.text)
            .put("emb", e.embedding.toJsonOrNull()),
    )

    @Synchronized fun appendRevision(index: Int, text: String) =
        appendLine(JSONObject().put("t", "r").put("i", index).put("text", text))

    @Synchronized fun readTranscript(): List<TranscriptEntry> {
        if (!transcriptFile.isFile) return emptyList()
        val map = LinkedHashMap<Int, TranscriptEntry>()
        transcriptFile.forEachLine { line ->
            val o = runCatching { JSONObject(line) }.getOrNull() ?: return@forEachLine // 잘린 마지막 줄은 무시
            when (o.optString("t")) {
                "u" -> map[o.getInt("i")] = TranscriptEntry(
                    o.getInt("i"), o.getLong("s"), o.getLong("e"),
                    if (o.isNull("sp")) null else o.getInt("sp"),
                    o.getString("raw"), o.getString("text"), o.optJSONArray("emb")?.toFloatArray(),
                )
                "r" -> map[o.getInt("i")]?.let { map[it.index] = it.copy(text = o.getString("text"), revised = true) }
            }
        }
        return map.values.sortedBy { it.index }
    }

    private fun appendLine(o: JSONObject) {
        FileOutputStream(transcriptFile, true).use { out ->
            out.write((o.toString() + "\n").toByteArray())
            out.fd.sync() // 기록이 디스크에 닿은 뒤에야 구간 파일을 지운다
        }
    }

    companion object {
        fun create(root: File, meta: SessionMeta): MeetingSession {
            val s = MeetingSession(File(root, meta.id).apply { mkdirs() })
            s.writeMeta(meta)
            return s
        }

        fun list(root: File): List<MeetingSession> =
            (root.listFiles { f -> f.isDirectory && File(f, "meta.json").isFile } ?: emptyArray())
                .map(::MeetingSession).sortedByDescending { it.id }

        private fun atomicWrite(f: File, text: String) {
            val tmp = File(f.parentFile, f.name + ".tmp")
            FileOutputStream(tmp).use { it.write(text.toByteArray()); it.fd.sync() }
            tmp.renameTo(f)
        }
    }
}

private fun FloatArray?.toJsonOrNull(): Any = this?.let { a -> JSONArray().apply { a.forEach { put(it.toDouble()) } } } ?: JSONObject.NULL

private fun JSONArray.toFloatArray(): FloatArray = FloatArray(length()) { getDouble(it).toFloat() }
