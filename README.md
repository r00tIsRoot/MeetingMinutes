# 회의록 작성 (MeetingMinutes)

회의를 **녹음하면서 발언 단위로 바로 전사**하고, 회의가 끝나면 사용자가 정한 **Markdown 양식**에 맞춰
**회의록 `.md`**를 만드는 Android 앱입니다. 전사·화자 구분·회의록 작성이 모두 기기 안에서 이루어지며,
모델을 받은 뒤에는 네트워크가 필요 없습니다.

- 전사: **Whisper large-v3-turbo** (sherpa-onnx) — [LMBridge KMP](https://github.com/r00tIsRoot/LMBridge_KMP) `kmp-speech`
- 발화 분할·화자 구분: **Silero VAD**, **CAM++** 화자 임베딩 — `kmp-speech`
- 회의록 작성: **Gemma 4** E4B/E2B (LiteRT-LM) — LMBridge KMP `kmp`

## 동작 흐름

```
마이크(16kHz) 또는 녹음 파일
 ├─▶ full.wav (전체 녹음, 5초마다 헤더 갱신 → 강제 종료돼도 재생 가능)
 └─▶ Silero VAD: 말이 멈춘 지점에서 발화 분할 (한 발화 최대 20초)
       └─▶ CAM++ 화자 임베딩 → 실시간 화자 번호 (1초 미만 발화는 미상)
             └─▶ 발화 묶기: 같은 화자 연속 발화를 최대 25초로 묶음 → queue/u_N.wav (전사 대기열)
전사 워커 (녹음과 동시에 진행, Whisper turbo만 메모리에 올림)
 ├─ 0.6초 미만 구간은 건너뜀, "다음 영상" 같은 Whisper 환각 문장은 버림
 └─ transcript.jsonl 에 기록(fsync) → 그 다음에 구간 파일 삭제
녹음 종료 + 대기열 비움 (Whisper 내리고 Gemma 올림)
 ├─▶ 화자 재군집(평균 연결) → 말한 시간 15초 미만 군집은 가장 가까운 화자에 합침
 │     → "참석자: A, B, C"를 적었으면 그 수 이하로 합침 → 화자1, 화자2…
 └─▶ 녹취가 길면 4,000자씩 메모로 정리 → 양식에 맞춘 회의록 → 후처리 → minutes.md
```

- **발언 단위 분할**: 단어가 구간 경계에서 잘리지 않고 침묵은 처리하지 않습니다.
- **앱이 아는 값은 앱이 채웁니다**: 일시(녹음 시작 시각 또는 파일 이름의 날짜)·참석자·회의명은 양식에 미리 넣고,
  생성 후에도 표의 그 칸을 앱 값으로 되돌립니다. 화자 라벨(`화자N`)과 글자 반복도 코드로 정리합니다.
- **화자 번호**는 회의 중에는 임시값이고, 끝난 뒤 전체 발언을 다시 묶어 확정합니다. 실명은 녹취로 분명할 때만
  "(추정)"과 함께 적습니다.

## 실측 (SM-S948N · 16GB, 실제 회의 녹음 41분 44초)

| 단계 | 설정 | 시간 | 최대 메모리(PSS) |
|---|---|---|---|
| 전사 | Whisper turbo · CPU 6스레드 | 약 24분 40초 (x0.59, 실시간보다 빠름) | 약 2.4GB |
| 회의록 | Gemma 4 E4B · GPU FP32 · KV 8,192 | 약 6~8분 | 약 6.7~7.0GB |

- 전사 CER 34.8% — 기준은 같은 회의를 다른 음성 인식 도구로 받아 적은 기록이라(사람이 고친 정답 아님)
  참고값입니다. 같은 구간 비교에서 Whisper turbo가 Qwen3-ASR 0.6B(44.2%)·Cohere Transcribe(42.4%)보다 나았습니다.
- 잡음 제거(GTCRN·DPDFNet2)는 CER을 오히려 약 7%p 높였고, Gemma로 녹취를 첨삭해도 0.1~0.3%p에 그쳐 넣지 않았습니다.

### GPU 정밀도 (FP16 → FP32)

LiteRT-LM 0.18 GPU의 기본 정밀도(FP16)에서는 입력이 약 4,000자를 넘으면 Gemma 4 출력이 깨졌습니다
(날짜 "2026-11-19" → "200000-11-19", 같은 글자 반복, 화자 라벨 무너짐). 같은 입력을 FP32로 돌리면 정확해서
GPU에서는 `setActivationPrecision(FLOAT32)`를 씁니다. FP32는 메모리를 더 써서 KV를 8,192로 맞췄습니다
(KV 16,384에서는 최대 10.8GB, 품질 차이 없음).

## 기기별 설정 (앱 정책, `engine/Budget.kt`)

| 기기 RAM | 회의록 모델(기본 권장) | 설정 | 근거 |
|---|---|---|---|
| 8GB 초과 | E4B | GPU FP32 · KV 8,192 | S948N 실측 |
| 4GB 초과 ~ 8GB | E2B | GPU FP32 · KV 8,192 | E2B 최대 4.0GB(S948N 측정). 8GB 기기 자체는 미측정 |
| 4GB 이하 | E2B | GPU FP16 · KV 4,096 · 녹취 2,000자 단위 | FP16 깨짐 길이보다 짧게 유지. 미측정 |

GPU를 쓸 수 없으면 CPU로 다시 시도합니다(CPU는 정확하지만 약 3배 느림).

## 중단·재개

회의 1건은 `Android/data/com.isroot.meetingminutes/files/sessions/<id>/`에 저장됩니다.

| 파일 | 내용 |
|------|------|
| `meta.json` | 상태(RECORDING / PROCESSING / WRITING / DONE) |
| `full.wav` | 전체 녹음(마이크 세션) · `input.audio` 가져온 파일 사본 |
| `queue/u_N.wav` + `.json` | 전사 대기 구간. 전사 결과가 기록된 뒤 삭제 |
| `transcript.jsonl` | 전사 결과(추가 전용 로그) |
| `transcript.md`, `minutes.md` | 최종 녹취록·회의록 |

앱이 강제 종료되면 "지난 회의 → 이어서"로 남은 대기열부터 다시 처리합니다. 녹음 중에 종료됐다면
`full.wav`에서 마지막으로 대기열에 들어간 지점 이후를 다시 분할해 이어 갑니다. 끝난 회의는 "다시 작성"으로
회의록만 새로 쓸 수 있습니다(양식을 바꿨을 때 등).

## 사용법

1. **모델**
   - 회의록용 Gemma 4: 앱에서 HuggingFace 토큰으로 받거나(게이트 모델 — 라이선스 동의 필요)
     `adb push gemma-4-E4B-it.litertlm /sdcard/Android/data/com.isroot.meetingminutes/files/`
   - 음성 모델(Whisper turbo · VAD · 화자, 약 1.07GB): **음성 모델 받기**(토큰 불필요)
2. **새 회의** — 회의 정보(회의명·일시·참석자를 `키: 값` 형식으로 적으면 회의록에 그대로 들어감), 화자 구분 선택 후
   **● 녹음 시작** 또는 **녹음 파일 가져오기**(녹음기 앱의 "공유"도 가능).
3. 녹음 중에는 실시간 녹취·대기 구간·처리 속도가 보입니다. 화면을 꺼도 포그라운드 서비스로 계속되며
   알림에서 녹음을 끝낼 수 있습니다.
4. **■ 녹음 종료** → 남은 구간 전사 → 회의록 작성 → 결과에서 수정·`.md 저장`·공유.
5. **양식** — 기본 양식(`app/src/main/assets/template_default.md`)을 편집하거나 `.md`를 불러옵니다.
   `{{...}}` 자리를 녹음 내용으로 채우고 제목·섹션·표 구조는 유지합니다.

## 빌드

```bash
./gradlew :app:assembleDebug        # APK (arm64-v8a)
./gradlew :app:testDebugUnitTest    # 순수 로직 테스트 29건
```

- `com.isroot.lmbridge-kmp:kmp-android:0.2.0`, `kmp-speech-android:0.2.0`
  (저장소 `https://r00tisroot.github.io/packages/`), Kotlin 2.4.21, AGP 8.13.2, minSdk 26.

## 구조

| 경로 | 역할 |
|------|------|
| `audio/` | 마이크 스트림, 파일 스트리밍 디코드(→16kHz mono), 리샘플러, WAV 기록 |
| `segment/` | 발화 분할·실시간 화자 번호(LMBridge 음성 모듈), 발화 묶기 |
| `session/` | 회의 1건의 디스크 상태(대기열·전사 로그·메타) |
| `minutes/` | 회의록 프롬프트, Gemma 호출, 생성 전후 처리(앱 값 채우기·화자 라벨·반복 정리) |
| `pipeline/MeetingPipeline.kt` | 입력 → 대기열 → 전사 → 마무리 흐름, 화면용 상태 |
| `service/MeetingService.kt` | 포그라운드 서비스(녹음 중 microphone, 이후 dataSync), WakeLock |
| `engine/` | Whisper·Gemma 엔진 관리, 기기별 예산(`Budget.kt`), GPU→CPU 폴백 |

## 한계

- 원거리·여러 사람 대화에서는 전사 오류가 여전히 많습니다(위 CER 참고). 회의록의 고유명사는 확인이 필요합니다.
- 여러 사람이 동시에 말하는 구간은 화자 구분·전사 모두 부정확할 수 있습니다.
- 1초 미만의 짧은 발화("네")는 화자를 정하지 않고 앞 발언에 붙입니다.
- 실제 사람 목소리를 마이크로 받아 실시간 전사까지 한 시험은 아직 없습니다(녹음 경로·서비스 동작은 확인).
- 4GB·8GB 기기 설정은 아직 실기기에서 측정하지 않았습니다.
