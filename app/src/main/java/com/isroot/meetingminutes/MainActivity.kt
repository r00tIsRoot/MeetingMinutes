package com.isroot.meetingminutes

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.isroot.meetingminutes.ui.MinutesApp
import com.isroot.meetingminutes.ui.MinutesTheme

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) { handleShare(intent); handleDebug(intent) }
        setContent { MinutesTheme { MinutesApp(vm) } }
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
