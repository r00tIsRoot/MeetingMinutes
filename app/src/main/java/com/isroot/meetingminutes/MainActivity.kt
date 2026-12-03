package com.isroot.meetingminutes

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.compose.ui.text.style.TextOverflow
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownTable
import com.mikepenz.markdown.compose.elements.MarkdownTableHeader
import com.mikepenz.markdown.compose.elements.MarkdownTableRow
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.markdownDimens
import com.isroot.meetingminutes.engine.ModelChoice
import com.isroot.meetingminutes.engine.ModelManager
import com.isroot.meetingminutes.minutes.MinutesPrompts
import com.isroot.meetingminutes.pipeline.LiveState
import com.isroot.meetingminutes.session.SessionState

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) { handleShare(intent); handleDebug(intent) }
        setContent { MaterialTheme { MinutesScreen(vm) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
        handleDebug(intent)
    }

    /** 실기기 실험용(디버그 빌드): adb shell am start -n …/.MainActivity --es dbg_rewrite <sessionId> → 회의록만 다시 작성 */
    private fun handleDebug(intent: Intent?) {
        if (!BuildConfig.DEBUG) return
        if (intent == null) return
        // 측정용: --ei dbg_kv 8192 --es dbg_backend cpu|gpu --es dbg_model E2B|E4B
        if (intent.hasExtra("dbg_kv")) com.isroot.meetingminutes.engine.EngineOverrides.maxTokens = intent.getIntExtra("dbg_kv", 0).takeIf { it > 0 }
        intent.getStringExtra("dbg_backend")?.let {
            com.isroot.meetingminutes.engine.EngineOverrides.backend =
                if (it == "cpu") com.isroot.lmbridge.LMBridge.Backend.CPU else com.isroot.lmbridge.LMBridge.Backend.GPU
        }
        intent.getStringExtra("dbg_model")?.let { vm.selectModel(com.isroot.meetingminutes.engine.ModelChoice.valueOf(it)) }
        intent.getStringExtra("dbg_rewrite")?.let(vm::rewriteMinutes)
    }

    /** 녹음기·파일 앱에서 "공유"로 넘어온 녹음 파일 → 바로 처리 */
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        if (BuildConfig.DEBUG) { // 실기기 실험용: adb로 옵션 지정
            if (intent.hasExtra("dbg_revise")) vm.setRevise(intent.getBooleanExtra("dbg_revise", true))
            if (intent.hasExtra("dbg_diarize")) vm.setDiarize(intent.getBooleanExtra("dbg_diarize", true))
        }
        val uri: Uri? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
        uri?.let(vm::importAudio)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MinutesScreen(vm: MainViewModel) {
    val s by vm.state.collectAsState()
    val live by vm.live.collectAsState()
    val ctx = LocalContext.current

    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importAudio) }
    val pickTemplate = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importTemplate) }
    val exportMd = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { it?.let(vm::exportTo) }
    val askPerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true) vm.startRecording()
    }
    fun startRecordingWithPermission() {
        val needed = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isEmpty()) vm.startRecording() else askPerms.launch(needed.toTypedArray())
    }

    Scaffold(topBar = { TopAppBar(title = { Text("회의록 작성 · 온디바이스 Whisper + Gemma 4") }) }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ModelCard(s, vm)

            if (live.running) {
                LiveCard(live, vm)
            } else {
                NewMeetingCard(
                    s, vm,
                    enabled = s.ready,
                    onRecord = ::startRecordingWithPermission,
                    onImport = { pickAudio.launch(arrayOf("audio/*")) },
                )
            }

            if (s.openSessionId != null && (s.openMinutes.isNotEmpty() || s.openTranscript.isNotEmpty() || live.minutes.isNotEmpty())) {
                ResultCard(s, live, vm, onExport = { exportMd.launch(vm.suggestedFileName()) })
            }

            TemplateCard(s, vm, onImport = { pickTemplate.launch(arrayOf("text/*", "application/octet-stream")) })
            HistoryCard(s, live, vm)
        }
    }

    s.error?.let { msg ->
        AlertDialog(
            onDismissRequest = vm::clearError,
            confirmButton = { TextButton(onClick = vm::clearError) { Text("확인") } },
            title = { Text("오류") }, text = { Text(msg) },
        )
    }
}

@Composable
private fun ModelCard(s: UiState, vm: MainViewModel) {
    val engine by vm.engine.collectAsState()
    Section("모델") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ModelChoice.entries.forEach { c ->
                FilterChip(selected = s.modelChoice == c, onClick = { vm.selectModel(c) }, label = { Text(c.label, fontSize = 12.sp) })
            }
        }
        val status = when (val p = s.modelPhase) {
            ModelPhase.NotDownloaded -> "다운로드 필요"
            is ModelPhase.Downloading -> "다운로드 중 ${p.percent}% · ${p.note}"
            ModelPhase.Available -> when (val e = engine) {
                is ModelManager.Phase.Ready -> "로드됨 · ${e.backend} · KV ${e.maxTokens}"
                ModelManager.Phase.Loading -> "로딩 중…"
                is ModelManager.Phase.Failed -> "로드 실패: ${e.message}"
                ModelManager.Phase.Idle -> "준비됨 (시작 시 로드)"
            }
            is ModelPhase.Failed -> p.message
        }
        Text("상태: $status", style = MaterialTheme.typography.bodyMedium)
        (s.modelPhase as? ModelPhase.Downloading)?.let { LinearProgressIndicator(progress = { it.percent / 100f }, modifier = Modifier.fillMaxWidth()) }
        if (s.modelPhase is ModelPhase.NotDownloaded || s.modelPhase is ModelPhase.Failed) {
            OutlinedTextField(
                value = s.hfToken, onValueChange = vm::setToken, label = { Text("HuggingFace 읽기 토큰 (hf_…)") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
            )
            Text("Gemma는 게이트 모델입니다. huggingface.co/${s.modelChoice.info.modelId} 에서 라이선스 동의 후 토큰을 발급하세요.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = vm::downloadModel) { Text("모델 다운로드") }
        }
        // 음성 모델(전사 Whisper turbo · VAD · 화자 임베딩)
        val speech = when (val d = s.speechDownload) {
            is ModelPhase.Downloading -> "다운로드 중 ${d.percent}% · ${d.note}"
            is ModelPhase.Failed -> d.message
            else -> if (s.speechMissingBytes == 0L) "준비됨 (Whisper turbo · VAD · 화자)" else "다운로드 필요 (${s.speechMissingBytes / 1_000_000}MB)"
        }
        Text("음성 모델: $speech", style = MaterialTheme.typography.bodyMedium)
        (s.speechDownload as? ModelPhase.Downloading)?.let { LinearProgressIndicator(progress = { it.percent / 100f }, modifier = Modifier.fillMaxWidth()) }
        if (s.speechMissingBytes > 0 && s.speechDownload !is ModelPhase.Downloading) {
            OutlinedButton(onClick = vm::downloadSpeechModels) { Text("음성 모델 받기") }
        }
    }
}

@Composable
private fun NewMeetingCard(s: UiState, vm: MainViewModel, enabled: Boolean, onRecord: () -> Unit, onImport: () -> Unit) {
    Section("새 회의") {
        OutlinedTextField(
            value = s.meetingInfo, onValueChange = vm::setMeetingInfo, modifier = Modifier.fillMaxWidth(),
            label = { Text("회의 정보 (선택)") },
            placeholder = { Text("회의명: 주간 개발 회의\n참석자: 김철수, 이영희, 박민수\n용어: 결제 모듈, 시안") },
            minLines = 3,
        )
        Text("참석자·용어를 적으면 전사 철자 교정에 쓰입니다.", style = MaterialTheme.typography.bodySmall)
        ToggleRow("화자 구분", "목소리로 발언자를 나눠 회의록에 표시", s.diarize, vm::setDiarize)
        ToggleRow("정확도 우선", "다음 발언까지 들은 뒤 이전 발언을 교정 (처리 시간 증가)", s.revise, vm::setRevise)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onRecord, enabled = enabled,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) { Text("● 녹음 시작") }
            OutlinedButton(onClick = onImport, enabled = enabled) { Text("녹음 파일 가져오기") }
        }
        Text("녹음하는 동안 발언 단위로 바로 전사합니다. 화면을 꺼도 계속됩니다.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ToggleRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(desc, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun LiveCard(l: LiveState, vm: MainViewModel) {
    Section(if (l.recording) "● 녹음 중 ${MinutesPrompts.timestamp(l.inputMs)}" else "처리 중") {
        Text(l.step, style = MaterialTheme.typography.bodyMedium)
        val lag = (l.inputMs - l.transcribedMs).coerceAtLeast(0)
        Text(
            buildString {
                append("전사 완료 ${MinutesPrompts.timestamp(l.transcribedMs)}")
                if (l.queued > 0) append(" · 대기 ${l.queued}구간")
                if (l.recording && lag > 0) append(" · 지연 ${MinutesPrompts.timestamp(lag)}")
                if (l.speakers > 0) append(" · 화자 ${l.speakers}명")
                l.realtimeFactor?.let { append(" · 처리 속도 x%.2f".format(it)) }
            },
            style = MaterialTheme.typography.bodySmall,
        )
        l.inputProgress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
            ?: if (!l.recording) LinearProgressIndicator(Modifier.fillMaxWidth()) else Unit
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (l.recording) Button(onClick = vm::stopRecording) { Text("■ 녹음 종료") }
            OutlinedButton(onClick = vm::cancel) { Text("중단") }
        }
        if (l.entries.isNotEmpty()) {
            Text("실시간 녹취", fontWeight = FontWeight.Bold)
            l.entries.takeLast(30).forEach { e ->
                val who = e.speaker?.let { "화자${it + 1} " } ?: ""
                Text(
                    "[${MinutesPrompts.timestamp(e.startMs)}] $who${e.text}" + if (e.revised) " ✎" else "",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text("✎ = 다음 발언 문맥으로 교정됨 · 화자 번호는 회의 종료 후 다시 정리됩니다", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun TemplateCard(s: UiState, vm: MainViewModel, onImport: () -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    Section("회의록 양식 (Markdown)") {
        Text("{{...}} 자리를 녹음 내용으로 채웁니다. 섹션·표 구조는 그대로 유지됩니다.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { editing = !editing }) { Text(if (editing) "접기" else "양식 편집") }
            OutlinedButton(onClick = onImport) { Text(".md 불러오기") }
            TextButton(onClick = vm::resetTemplate) { Text("기본값") }
        }
        if (editing) {
            OutlinedTextField(
                value = s.template, onValueChange = vm::setTemplate, modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp),
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            )
        }
    }
}

/**
 * 회의록 미리보기. 라이브러리 기본값은 데스크톱 기준이라 휴대폰에 맞게 줄인다.
 * - 제목: display 크기 → title 크기
 * - 표: 칸 폭 96dp(3열도 화면 안에 들어오게), 칸 안 줄바꿈 허용(기본은 한 줄 + "…")
 */
@Composable
private fun MinutesMarkdown(text: String) {
    val t = MaterialTheme.typography
    val body = t.bodyMedium
    Markdown(
        content = text,
        modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp),
        typography = markdownTypography(
            h1 = t.titleLarge, h2 = t.titleMedium, h3 = t.titleSmall,
            h4 = t.titleSmall, h5 = t.bodyLarge, h6 = t.bodyLarge,
            text = body, paragraph = body, ordered = body, bullet = body, list = body, table = t.bodySmall,
        ),
        dimens = markdownDimens(tableCellWidth = 96.dp, tableCellPadding = 8.dp),
        components = markdownComponents(
            table = { m ->
                MarkdownTable(
                    content = m.content, node = m.node, style = m.typography.table,
                    headerBlock = { c, n, w, s -> MarkdownTableHeader(c, n, w, s, maxLines = Int.MAX_VALUE, overflow = TextOverflow.Clip) },
                    rowBlock = { c, n, w, s -> MarkdownTableRow(c, n, w, s, maxLines = Int.MAX_VALUE, overflow = TextOverflow.Clip) },
                )
            },
        ),
    )
}

@Composable
private fun ResultCard(s: UiState, l: LiveState, vm: MainViewModel, onExport: () -> Unit) {
    val writing = l.running && l.sessionId == s.openSessionId
    val minutes = if (writing && l.minutes.isNotEmpty()) l.minutes else s.openMinutes
    var tab by remember { mutableIntStateOf(0) }
    var editMode by rememberSaveable { mutableStateOf(false) }
    val ctx = LocalContext.current
    Section("결과 · ${s.openSessionId}") {
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("회의록.md") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("녹취록") })
        }
        if (tab == 0) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !editMode, onClick = { editMode = false }, label = { Text("미리보기") })
                FilterChip(selected = editMode, onClick = { editMode = true }, label = { Text("편집") }, enabled = !writing)
            }
            if (editMode && !writing) {
                OutlinedTextField(
                    value = minutes, onValueChange = vm::setMinutes,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
            } else {
                // 마크다운 렌더링(표·목록·제목). 작성 중에도 실시간으로 갱신된다.
                SelectionContainer { MinutesMarkdown(minutes.ifBlank { "(아직 없음)" }) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onExport, enabled = !writing && minutes.isNotBlank()) { Text(".md 파일로 저장") }
                OutlinedButton(
                    enabled = !writing && minutes.isNotBlank(),
                    onClick = {
                        val send = Intent(Intent.ACTION_SEND).setType("text/markdown")
                            .putExtra(Intent.EXTRA_SUBJECT, vm.suggestedFileName()).putExtra(Intent.EXTRA_TEXT, minutes)
                        ctx.startActivity(Intent.createChooser(send, "회의록 공유"))
                    },
                ) { Text("공유") }
            }
            s.savedPath?.let { Text("저장됨: $it", style = MaterialTheme.typography.bodySmall) }
        } else {
            SelectionContainer {
                Text(s.openTranscript.ifEmpty { "(아직 없음)" }, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
private fun HistoryCard(s: UiState, l: LiveState, vm: MainViewModel) {
    if (s.sessions.isEmpty()) return
    Section("지난 회의") {
        s.sessions.take(20).forEach { item ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(item.title, style = MaterialTheme.typography.bodyMedium)
                    val st = when (item.state) {
                        SessionState.DONE -> "완료"
                        SessionState.RECORDING -> "녹음 중단됨"
                        SessionState.PROCESSING -> "전사 미완료 (대기 ${item.pending})"
                        SessionState.WRITING -> "회의록 작성 미완료"
                        SessionState.FAILED -> "실패"
                    } + (item.error?.let { " · $it" } ?: "")
                    Text(st, style = MaterialTheme.typography.bodySmall)
                }
                val active = l.running && l.sessionId == item.id
                if (!active && item.state != SessionState.DONE) {
                    TextButton(onClick = { vm.resume(item.id) }, enabled = !l.running) { Text("이어서") }
                }
                if (item.state == SessionState.DONE) {
                    TextButton(onClick = { vm.rewriteMinutes(item.id) }, enabled = !l.running) { Text("다시 작성") }
                }
                TextButton(onClick = { vm.open(item.id) }) { Text("열기") }
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
