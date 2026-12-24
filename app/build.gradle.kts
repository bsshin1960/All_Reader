import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

val keystoreProps = Properties()
val keystorePropsFile = rootProject.file("keystore.properties")
if (keystorePropsFile.exists()) {
    keystorePropsFile.inputStream().use { keystoreProps.load(it) }
}

android {
    namespace = "com.bf.allreader"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.bf.allreader"
        minSdk = 26
        targetSdk = 36
        versionCode = 19
        versionName = "0.941"
        // AI 부품은 최신 휴대폰(64비트 ARM)용만 넣어 용량을 줄인다
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    // AI 모델 파일은 압축하지 않아야 바로 읽을 수 있다
    androidResources {
        noCompress += listOf("tflite")
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            if (keystorePropsFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    // 휴대폰 안 AI 실행(인터넷 사용 안 함, 16KB 메모리 페이지 정렬 공식 지원 LiteRT)
    implementation("com.google.ai.edge.litert:litert:1.4.0")
    // 새 PDF 엔진(pdfium, Apache-2.0): 암호·목차·링크·글자 찾기를 모든 휴대폰에서
    implementation("io.legere:pdfiumandroid:1.0.32")
    // 온디바이스 한국어·일본어·중국어·영문 OCR(방식 A 번들형, 100% 오프라인 · 중국 기기 완벽 호환)
    implementation("com.google.mlkit:text-recognition-korean:16.0.1")
    implementation("com.google.mlkit:text-recognition-japanese:16.0.1")
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    // Google 공식 로그인(OAuth 2.0) — 앱 내 Google Drive 전용 탐색기 연동용
    implementation("com.google.android.gms:play-services-auth:21.3.0")
    // 경량 오디오·동영상 재생 엔진(Media3 ExoPlayer: MP3/M4A/WAV/FLAC/OGG, MP4/MKV/MOV/WEBM/AVI)
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
}
