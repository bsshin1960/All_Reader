# All Reader (com.bf.allreader) R8 난독화 및 보안 최적화 규칙

# 1. 클래스/패키지 구조 평탄화(리버스 엔지니어링 난이도 상향)
-repackageclasses 'o'
-allowaccessmodification

# 2. 릴리스 빌드에서 내부 디버그 로그 제거 (동작 추적 방지)
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# 3. 네이티브(JNI) 연동 라이브러리 필수 보존 (크래시 방지)
-keep class io.legere.pdfiumandroid.** { *; }
-keep class org.tensorflow.lite.** { *; }
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.auth.** { *; }
-keep class androidx.media3.** { *; }

# 4. XML 레이아웃에서 참조되는 커스텀 뷰 생성자 보존
-keepclasseswithmembers class com.bf.allreader.** extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# 5. 불필요한 경고 억제 (선택적 참조 라이브러리)
-dontwarn org.tensorflow.lite.**
-dontwarn com.google.mlkit.**
-dontwarn io.legere.pdfiumandroid.**
