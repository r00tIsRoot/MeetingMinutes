package com.isroot.meetingminutes.ui

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.isroot.meetingminutes.MainViewModel
import com.isroot.meetingminutes.ModelPhase
import com.isroot.meetingminutes.SessionSummary
import com.isroot.meetingminutes.UiState
import com.isroot.meetingminutes.engine.ModelChoice
import com.isroot.meetingminutes.engine.ModelManager
import com.isroot.meetingminutes.engine.SpeechEngine
import com.isroot.meetingminutes.minutes.MinutesPrompts
import com.isroot.meetingminutes.pipeline.LiveState
import com.isroot.meetingminutes.session.SessionSource
import com.isroot.meetingminutes.session.SessionState
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownTable
import com.mikepenz.markdown.compose.elements.MarkdownTableHeader
import com.mikepenz.markdown.compose.elements.MarkdownTableRow
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.markdownDimens
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * 화면 구성(사용 빈도 순):
 *  - 홈: 녹음 시작이 첫 동작. 그 아래 지난 회의 목록. 모델·양식 같은 준비 작업은 설정으로 뺀다.
 *  - 회의: 진행 상태(녹음 중 → 받아 적는 중 → 회의록 작성 중)와 결과(회의록·녹취록).
 *  - 설정: 모델 선택·다운로드, 받아쓰기 옵션, 회의록 양식.
 * 같은 모양 카드를 쌓지 않고 목록·구분선·여백으로 묶는다.
 */
private enum class Screen { Home, Meeting, Settings }

@Composable
fun MinutesApp(vm: MainViewModel) {
    val s by vm.state.collectAsState()
    val live by vm.live.collectAsState()
    val ctx = LocalContext.current
    var screen by rememberSaveable { mutableStateOf(Screen.Home) }

    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importAudio) }
    val pickTemplate = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importTemplate) }
    val exportMd = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { it?.let(vm::exportTo) }
    val askPerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true) vm.startRecording()
    }
    fun record() {
        val needed = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isEmpty()) vm.startRecording() else askPerms.launch(needed.toTypedArray())
    }

    // 녹음·가져오기를 시작하면(서비스가 연 세션이 화면의 세션과 같으면) 회의 화면으로 간다.
    LaunchedEffect(live.running, live.sessionId) {
        if (live.running && live.sessionId != null && live.sessionId == s.openSessionId) screen = Screen.Meeting
    }
    BackHandler(enabled = screen != Screen.Home) { screen = Screen.Home }

    when (screen) {
        Screen.Home -> HomeScreen(
            s, live, vm,
            onRecord = ::record,
            onImport = { pickAudio.launch(arrayOf("audio/*")) },
            onOpen = { id -> vm.open(id); screen = Screen.Meeting },
            onSettings = { screen = Screen.Settings },
        )
        Screen.Meeting -> MeetingScreen(
            s, live, vm,
            onBack = { screen = Screen.Home },
            onExport = { exportMd.launch(vm.suggestedFileName()) },
        )
        Screen.Settings -> SettingsScreen(
            s, vm,
            onBack = { screen = Screen.Home },
            onImportTemplate = { pickTemplate.launch(arrayOf("text/*", "application/octet-stream")) },
        )
    }

    s.error?.let { msg ->
        AlertDialog(
            onDismissRequest = vm::clearError,
            confirmButton = { TextButton(onClick = vm::clearError) { Text("확인") } },
            title = { Text("처리하지 못했습니다") }, text = { Text(msg) },
        )
    }
}

// ── 홈 ─────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen(
    s: UiState, live: LiveState, vm: MainViewModel,
    onRecord: () -> Unit, onImport: () -> Unit, onOpen: (String) -> Unit, onSettings: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("회의록") },
                actions = { IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, contentDescription = "설정") } },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (!s.ready) item { SetupNotice(s, onSettings) }
            if (live.running) item { RunningBanner(live) { live.sessionId?.let(onOpen) } }
            item { StartBlock(s, vm, enabled = s.ready && !live.running, onRecord = onRecord, onImport = onImport) }
            item {
                Text(
                    "지난 회의", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 4.dp),
                )
            }
            if (s.sessions.isEmpty()) {
                item {
                    Text(
                        "아직 회의가 없습니다. 녹음을 시작하거나 녹음 파일을 가져오면 여기에 쌓입니다.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
            items(s.sessions, key = { it.id }) { item ->
                SessionRow(item, running = live.running && live.sessionId == item.id) { onOpen(item.id) }
                HorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

@Composable
private fun SetupNotice(s: UiState, onSettings: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("처음 한 번, 모델을 받아야 합니다", style = MaterialTheme.typography.titleSmall)
            val llm = if (s.modelPhase is ModelPhase.Available) "준비됨" else "필요 (${s.modelChoice.label})"
            val speech = if (s.speechMissingBytes == 0L) "준비됨" else "필요 (${s.speechMissingBytes / 1_000_000}MB)"
            Text("회의록 작성 모델: $llm\n음성 인식 모델: $speech", style = MaterialTheme.typography.bodyMedium)
            Text("받은 뒤에는 인터넷 없이 기기 안에서만 처리합니다.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = onSettings) { Text("모델 받으러 가기") }
        }
    }
}

@Composable
private fun RunningBanner(l: LiveState, onClick: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clickable(onClick = onClick),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (l.recording) RecDot()
            Column(Modifier.weight(1f).padding(start = if (l.recording) 12.dp else 0.dp)) {
                Text(stageLabel(l), style = MaterialTheme.typography.titleSmall)
                Text(progressLine(l), style = MaterialTheme.typography.bodySmall)
            }
            Text("보기", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun StartBlock(s: UiState, vm: MainViewModel, enabled: Boolean, onRecord: () -> Unit, onImport: () -> Unit) {
    var showInfo by rememberSaveable { mutableStateOf(s.meetingInfo.isNotBlank()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = onRecord, enabled = enabled, modifier = Modifier.fillMaxWidth().height(56.dp)) {
            if (enabled) { RecDot(MaterialTheme.colorScheme.onPrimary); Spacer(Modifier.width(10.dp)) }
            Text("녹음 시작", style = MaterialTheme.typography.titleMedium)
        }
        OutlinedButton(onClick = onImport, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text("녹음 파일 가져오기") }
        Text(
            "녹음하는 동안 바로 받아 적고, 끝나면 양식대로 회의록을 씁니다. 화면을 꺼도 계속됩니다.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (showInfo) {
            OutlinedTextField(
                value = s.meetingInfo, onValueChange = vm::setMeetingInfo, modifier = Modifier.fillMaxWidth(),
                label = { Text("회의 정보") },
                placeholder = { Text("회의명: 주간 개발 회의\n참석자: 김철수, 이영희\n용어: 결제 모듈, 시안") },
                supportingText = { Text("참석자 이름과 용어를 적으면 받아쓰기 철자 교정에 씁니다.") },
                minLines = 3,
            )
        } else {
            TextButton(onClick = { showInfo = true }, contentPadding = PaddingValues(0.dp)) { Text("회의 정보 추가 (선택)") }
        }
    }
}

@Composable
private fun SessionRow(item: SessionSummary, running: Boolean, onClick: () -> Unit) {
    val status = when {
        running -> "처리 중"
        item.state == SessionState.DONE -> null
        item.error != null -> "실패"
        item.state == SessionState.RECORDING -> "녹음이 중간에 끊김"
        item.state == SessionState.PROCESSING -> "받아쓰기 미완료"
        item.state == SessionState.WRITING -> "회의록 미완료"
        else -> "실패"
    }
    ListItem(
        headlineContent = { Text(sessionTitle(item)) },
        supportingContent = {
            val src = if (item.source == SessionSource.MIC) "녹음" else "파일 · ${item.audioName}"
            Text(listOfNotNull(src, duration(item.durationMs)).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        trailingContent = status?.let {
            { Text(it, style = MaterialTheme.typography.labelMedium, color = if (running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        modifier = Modifier.clickable(onClick = onClick),
    )
}

// ── 회의 ───────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MeetingScreen(s: UiState, l: LiveState, vm: MainViewModel, onBack: () -> Unit, onExport: () -> Unit) {
    val id = s.openSessionId
    val summary = s.sessions.firstOrNull { it.id == id }
    val running = l.running && l.sessionId == id
    val minutes = if (running && l.minutes.isNotEmpty()) l.minutes else s.openMinutes
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로") } },
                title = { Text(summary?.let { sessionTitle(it, short = true) } ?: "회의", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                actions = {
                    if (!running && minutes.isNotBlank()) {
                        IconButton(onClick = { shareText(ctx, vm.suggestedFileName(), minutes) }) { Icon(Icons.Default.Share, contentDescription = "회의록 공유") }
                    }
                    if (!running && id != null) {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "더 보기") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            if (minutes.isNotBlank()) DropdownMenuItem(text = { Text(".md 파일로 저장") }, onClick = { menu = false; onExport() })
                            when (summary?.state) {
                                SessionState.DONE -> DropdownMenuItem(
                                    text = { Text("지금 양식으로 회의록 다시 쓰기") }, enabled = !l.running,
                                    onClick = { menu = false; vm.rewriteMinutes(id) },
                                )
                                null -> {}
                                else -> DropdownMenuItem(text = { Text("이어서 처리") }, enabled = !l.running, onClick = { menu = false; vm.resume(id) })
                            }
                        }
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            if (running) ProgressPanel(l, vm)
            if (running && minutes.isEmpty()) {
                LiveTranscript(l, Modifier.weight(1f))
            } else {
                val empty = when {
                    running -> "받아쓰기가 끝나면 양식대로 회의록을 씁니다."
                    summary?.state == SessionState.DONE -> "회의록이 비어 있습니다."
                    summary?.error != null -> "처리하지 못했습니다: ${summary.error}\n\n오른쪽 위 ⋮ 메뉴의 \"이어서 처리\"로 다시 시도할 수 있습니다."
                    else -> "처리가 중간에 멈췄습니다. 오른쪽 위 ⋮ 메뉴의 \"이어서 처리\"로 계속할 수 있습니다."
                }
                ResultTabs(s, minutes, editable = !running, emptyMinutes = empty, vm = vm, modifier = Modifier.weight(1f))
            }
            s.savedPath?.let {
                Text("저장됨: $it", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp))
            }
        }
    }
}

@Composable
private fun ProgressPanel(l: LiveState, vm: MainViewModel) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (l.recording) { RecDot(); Spacer(Modifier.width(10.dp)) }
            Text(stageLabel(l), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (l.recording) Text(MinutesPrompts.timestamp(l.inputMs), style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Monospace)
        }
        val p = l.inputProgress ?: if (!l.recording && l.inputMs > 0 && l.state == SessionState.PROCESSING) (l.transcribedMs.toFloat() / l.inputMs).coerceIn(0f, 1f) else null
        if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
        else if (!l.recording) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(progressLine(l), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (l.recording) Button(onClick = vm::stopRecording) { Text("녹음 끝내기") }
            TextButton(onClick = vm::cancel) { Text("중단") }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun LiveTranscript(l: LiveState, modifier: Modifier) {
    if (l.entries.isEmpty()) {
        Text(
            if (l.recording) "말소리가 들리면 여기에 받아 적습니다." else "받아 적는 중입니다.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.padding(16.dp),
        )
        return
    }
    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(l.entries.takeLast(200), key = { it.index }) { e ->
            Utterance(MinutesPrompts.timestamp(e.startMs), e.speaker?.let { "화자${it + 1}" }, e.text + if (e.revised) " ✎" else "")
        }
        item {
            Text("화자 번호는 회의가 끝난 뒤 다시 정리됩니다.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ResultTabs(s: UiState, minutes: String, editable: Boolean, emptyMinutes: String, vm: MainViewModel, modifier: Modifier) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var editing by rememberSaveable { mutableStateOf(false) }
    Column(modifier) {
        TabRow(selectedTabIndex = tab, containerColor = MaterialTheme.colorScheme.background) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("회의록") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("녹취록") })
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) {
            if (tab == 0) {
                if (editable && minutes.isNotBlank()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { editing = !editing }) { Text(if (editing) "편집 끝" else "편집") }
                    }
                }
                when {
                    minutes.isBlank() -> EmptyText(emptyMinutes)
                    editing && editable -> OutlinedTextField(
                        value = minutes, onValueChange = vm::setMinutes,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 320.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                    else -> SelectionContainer { MinutesMarkdown(minutes) }
                }
            } else {
                if (s.openTranscript.isBlank()) EmptyText("녹취록이 아직 없습니다.")
                else SelectionContainer { TranscriptView(s.openTranscript) }
            }
        }
    }
}

/** "[mm:ss] 화자N: 내용" 줄을 시각·화자·내용으로 나눠 보여 준다. 형식이 다른 줄은 그대로. */
@Composable
private fun TranscriptView(md: String) {
    val line = Regex("""^\[([\d:]+)]\s*(?:(화자\d+):\s*)?(.*)$""")
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        md.lines().filter { it.isNotBlank() }.forEach { raw ->
            val m = line.find(raw.trim())
            if (m == null) Text(raw, style = MaterialTheme.typography.bodyMedium)
            else Utterance(m.groupValues[1], m.groupValues[2].ifEmpty { null }, m.groupValues[3])
        }
    }
}

@Composable
private fun Utterance(time: String, speaker: String?, text: String) {
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(time, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
            speaker?.let { Text(it, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary) }
        }
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * 회의록 미리보기. 라이브러리 기본값은 데스크톱 기준이라 휴대폰에 맞게 줄인다.
 * - 제목: display 크기 → title 크기
 * - 표: 칸 폭 96dp(3열도 화면 안에 들어오게), 칸 안 줄바꿈 허용(기본은 한 줄 + "…")
 * 렌더러는 0.33.0 고정: 0.34+는 Compose 1.8 API를 호출해 이 앱(Compose 1.7)에서 실행 중 종료된다.
 */
@Composable
private fun MinutesMarkdown(text: String) {
    val t = MaterialTheme.typography
    val body = t.bodyMedium
    Markdown(
        content = text,
        modifier = Modifier.fillMaxWidth(),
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
                    headerBlock = { c, n, w, st -> MarkdownTableHeader(c, n, w, st, maxLines = Int.MAX_VALUE, overflow = TextOverflow.Clip) },
                    rowBlock = { c, n, w, st -> MarkdownTableRow(c, n, w, st, maxLines = Int.MAX_VALUE, overflow = TextOverflow.Clip) },
                )
            },
        ),
    )
}

// ── 설정 ───────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(s: UiState, vm: MainViewModel, onBack: () -> Unit, onImportTemplate: () -> Unit) {
    val engine by vm.engine.collectAsState()
    val ctx = LocalContext.current
    val recommended = remember { ModelChoice.recommendedFor(totalMemBytes(ctx)) }
    var editTemplate by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로") } },
                title = { Text("설정") },
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Group("회의록 작성 모델") {
                ModelChoice.entries.forEach { c ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = s.modelChoice == c, onClick = { vm.selectModel(c) }, role = Role.RadioButton).padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = s.modelChoice == c, onClick = null)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(c.label + if (c == recommended) " · 이 기기 권장" else "", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                if (c == ModelChoice.E4B) "더 꼼꼼하게 정리합니다. 메모리 8GB 넘는 기기용." else "가볍고 빠릅니다. 메모리 8GB 이하 기기용.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                val status = when (val p = s.modelPhase) {
                    ModelPhase.NotDownloaded -> "받아야 합니다"
                    is ModelPhase.Downloading -> "받는 중 ${p.percent}% · ${p.note}"
                    ModelPhase.Available -> when (val e = engine) {
                        is ModelManager.Phase.Ready -> "불러옴 · ${e.backend} · KV ${e.maxTokens}"
                        ModelManager.Phase.Loading -> "불러오는 중…"
                        is ModelManager.Phase.Failed -> "불러오기 실패: ${e.message}"
                        ModelManager.Phase.Idle -> "준비됨 (회의록을 쓸 때 불러옵니다)"
                    }
                    is ModelPhase.Failed -> p.message
                }
                Text(status, style = MaterialTheme.typography.bodyMedium)
                (s.modelPhase as? ModelPhase.Downloading)?.let { LinearProgressIndicator(progress = { it.percent / 100f }, modifier = Modifier.fillMaxWidth()) }
                if (s.modelPhase is ModelPhase.NotDownloaded || s.modelPhase is ModelPhase.Failed) {
                    OutlinedTextField(
                        value = s.hfToken, onValueChange = vm::setToken, label = { Text("Hugging Face 읽기 토큰 (hf_…)") },
                        singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                        supportingText = { Text("huggingface.co/${s.modelChoice.info.modelId} 에서 라이선스에 동의한 뒤 토큰을 발급하세요.") },
                    )
                    Button(onClick = vm::downloadModel, enabled = s.hfToken.isNotBlank()) { Text("모델 받기") }
                }
            }
            Group("음성 인식 모델") {
                val speech = when (val d = s.speechDownload) {
                    is ModelPhase.Downloading -> "받는 중 ${d.percent}% · ${d.note}"
                    is ModelPhase.Failed -> d.message
                    else -> if (s.speechMissingBytes == 0L) "준비됨 · ${SpeechEngine.recognizerName(ctx)}, 말소리 감지, 화자 구분" else "받아야 합니다 (${s.speechMissingBytes / 1_000_000}MB, 토큰 필요 없음)"
                }
                Text(speech, style = MaterialTheme.typography.bodyMedium)
                (s.speechDownload as? ModelPhase.Downloading)?.let { LinearProgressIndicator(progress = { it.percent / 100f }, modifier = Modifier.fillMaxWidth()) }
                if (s.speechMissingBytes > 0 && s.speechDownload !is ModelPhase.Downloading) {
                    Button(onClick = vm::downloadSpeechModels) { Text("음성 모델 받기") }
                }
            }
            Group("받아쓰기") {
                ToggleRow("화자 구분", "목소리로 발언자를 나눠 회의록에 표시합니다.", s.diarize, vm::setDiarize)
                ToggleRow("정확도 우선", "다음 발언까지 들은 뒤 앞 발언을 고칩니다. 처리 시간이 늘어납니다.", s.revise, vm::setRevise)
            }
            Group("회의록 양식") {
                Text(
                    "Markdown 양식의 {{...}} 자리를 회의 내용으로 채웁니다. 섹션과 표 구조는 그대로 둡니다.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { editTemplate = !editTemplate }) { Text(if (editTemplate) "편집 닫기" else "양식 편집") }
                    OutlinedButton(onClick = onImportTemplate) { Text(".md 불러오기") }
                    TextButton(onClick = vm::resetTemplate) { Text("기본값") }
                }
                if (editTemplate) {
                    OutlinedTextField(
                        value = s.template, onValueChange = vm::setTemplate, modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
            }
        }
    }
}

@Composable
private fun Group(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        content()
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun ToggleRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

// ── 공통 ───────────────────────────────────────────────────────────────────

@Composable
private fun RecDot(color: androidx.compose.ui.graphics.Color = if (androidx.compose.foundation.isSystemInDarkTheme()) MinutesColors.RecordingDark else MinutesColors.Recording) {
    Box(Modifier.size(10.dp).background(color, CircleShape))
}

@Composable
private fun EmptyText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
}

private fun stageLabel(l: LiveState): String = when {
    l.recording -> "녹음 중"
    l.state == SessionState.WRITING -> "회의록 작성 중"
    l.inputProgress != null -> "녹음 파일 읽는 중"
    else -> "받아 적는 중"
}

private fun progressLine(l: LiveState): String = buildList {
    if (l.recording) {
        val lag = (l.inputMs - l.transcribedMs).coerceAtLeast(0)
        add("받아 적음 ${MinutesPrompts.timestamp(l.transcribedMs)}" + if (lag > 30_000) " (뒤처짐 ${MinutesPrompts.timestamp(lag)})" else "")
    } else if (l.state != SessionState.WRITING && l.inputMs > 0) {
        add("${MinutesPrompts.timestamp(l.transcribedMs)} / ${MinutesPrompts.timestamp(l.inputMs)}")
    }
    if (l.queued > 0) add("대기 ${l.queued}구간")
    if (l.speakers > 0) add("화자 ${l.speakers}명")
    if (l.step.isNotBlank() && !l.recording) add(l.step)
}.joinToString(" · ")

private val titleFormat = SimpleDateFormat("M월 d일 (E) a h:mm", Locale.KOREAN)
/** 회의 화면 상단 막대용: 공유·더보기 아이콘과 함께 들어가도록 요일을 뺀다. */
private val shortTitleFormat = SimpleDateFormat("M월 d일 a h:mm", Locale.KOREAN)

private fun sessionTitle(item: SessionSummary, short: Boolean = false): String {
    val ms = item.createdAt.takeIf { it > 0 }
        ?: runCatching { SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(item.id)?.time }.getOrNull()
    return ms?.let { (if (short) shortTitleFormat else titleFormat).format(Date(it)) } ?: item.title
}

private fun duration(ms: Long): String? {
    if (ms <= 0) return null
    val m = ms / 60_000
    return when {
        m >= 60 -> "${m / 60}시간 ${m % 60}분"
        m > 0 -> "${m}분"
        else -> "${ms / 1000}초"
    }
}

private fun shareText(ctx: Context, subject: String, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/markdown")
        .putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, text)
    ctx.startActivity(Intent.createChooser(send, "회의록 공유"))
}

private fun totalMemBytes(ctx: Context): Long {
    val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    return ActivityManager.MemoryInfo().also(am::getMemoryInfo).totalMem
}
