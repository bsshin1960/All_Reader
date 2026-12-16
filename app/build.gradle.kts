plugins {
    alias(libs.plugins.android.application)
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
        versionCode = 16
        versionName = "0.91"
        // AI 부품은 최신 휴대폰(64비트 ARM)용만 넣어 용량을 줄인다
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    // AI 모델 파일은 압축하지 않아야 바로 읽을 수 있다
    androidResources {
        noCompress += listOf("tflite")
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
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
    // 휴대폰 안 AI 실행(인터넷 사용 안 함)
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
    // 새 PDF 엔진(pdfium, Apache-2.0): 암호·목차·링크·글자 찾기를 모든 휴대폰에서
    implementation("io.legere:pdfiumandroid:1.0.32")
    // 온디바이스 한국어·영문 OCR(번들형, 인터넷 불필요)
    implementation("com.google.mlkit:text-recognition-korean:16.0.1")
    // Google 공식 로그인(OAuth 2.0) — 앱 내 Google Drive 전용 탐색기 연동용
    implementation("com.google.android.gms:play-services-auth:21.3.0")
}
