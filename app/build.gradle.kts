plugins {
    id("com.android.application")
    kotlin("android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.isroot.meetingminutes"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.isroot.meetingminutes"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "2.0"
        // sherpa-onnx(VAD·화자 임베딩)와 litertlm 모두 arm64 기기 대상
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // 온디바이스 LLM(회의록 작성) + 음성(VAD·Whisper 전사·화자 임베딩). 같은 PlatformContext·다운로드 관리자를 쓴다.
    implementation("com.isroot.lmbridge-kmp:kmp-android:0.2.0")
    implementation("com.isroot.lmbridge-kmp:kmp-speech-android:0.2.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    // 회의록 미리보기의 마크다운 렌더링(표 지원)
    implementation("com.mikepenz:multiplatform-markdown-renderer-m3:0.33.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // MeetingSession 테스트(android.jar의 org.json은 스텁)
}
