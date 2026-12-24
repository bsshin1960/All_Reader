package com.bf.allreader

import android.app.Activity
import android.content.Context
import android.view.View
import android.widget.Toast
import android.content.res.Configuration
import android.util.TypedValue
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * 형식 등록표: 확장자 → 형식, 사용 가능 여부.
 * 새 형식을 개발하면 available 을 true 로 바꾸고 엔진을 연결한다.
 */
enum class DocFormat(
    val label: String,
    val badge: String,
    val color: Int,
    val extensions: List<String>,
    val available: Boolean,
    val plannedVersion: String,
    val tabLabel: String = badge
) {
    PDF("PDF", "PDF", 0xFFE5383B.toInt(), listOf("pdf"), true, "v1.0", "PDF"),
    WORD("Word", "DOC", 0xFF2F6FED.toInt(), listOf("doc", "docx"), true, "v1.1", "WORD"),
    PPT("PPT", "PPT", 0xFFF26B21.toInt(), listOf("ppt", "pptx"), true, "v1.1", "PPT"),
    EXCEL("Excel", "XLS", 0xFF1E9E5A.toInt(), listOf("xls", "xlsx"), true, "v1.1", "EXCEL"),
    HWP("HWP", "HWP", 0xFF1BA1D6.toInt(), listOf("hwp", "hwpx", "odt", "jtd", "wps", "ofd"), true, "v0.94", "HWP"),
    TXT("텍스트", "TXT", 0xFF5B6475.toInt(), listOf("txt"), true, "v1.2", "TXT"),
    IMG("이미지", "IMG", 0xFF8E44AD.toInt(), listOf("jpg", "jpeg", "png", "gif", "bmp", "webp"), true, "v1.2", "IMG"),
    AUDIO("오디오", "AUD", 0xFF00897B.toInt(), listOf("mp3", "m4a", "wav", "flac", "ogg"), true, "v0.93", "AUDIO"),
    VIDEO("동영상", "VID", 0xFFC2185B.toInt(), listOf("mp4", "mkv", "mov", "webm", "avi"), true, "v0.93", "VIDEO");

    val isMedia: Boolean get() = this == AUDIO || this == VIDEO

    /**
     * 국가별 대표 워드프로세서 탭 1칸 자동 표기:
     * - 한국어(ko): HWP / 일본어(ja): JTD / 중국어(zh): WPS / 영어·글로벌: ODT
     * - 내부적으로는 6종 확장자(.hwp/.hwpx/.odt/.jtd/.wps/.ofd)를 모두 통합 지원한다.
     */
    fun localizedTabLabel(): String {
        if (this != HWP) return tabLabel
        return when (java.util.Locale.getDefault().language) {
            "ko" -> "HWP"
            "ja" -> "JTD"
            "zh" -> "WPS"
            else -> "ODT"
        }
    }

    val developingMessage: String
        get() = if (this == HWP) "한글(HWP) 보기는 개발 중입니다. ($plannedVersion 예정)"
        else "$label 보기는 개발 중입니다. ($plannedVersion 예정)"

    companion object {
        fun fromName(name: String): DocFormat? {
            val ext = name.substringAfterLast('.', "").lowercase()
            return entries.firstOrNull { ext in it.extensions }
        }

        val allExtensions: List<String>
            get() = entries.flatMap { it.extensions }
    }
}

/** 기능 목록표: 추후 개발 기능. 개발되면 enabled 를 true 로 바꾼다. */
enum class Feature(val title: String, val plannedVersion: String, val enabled: Boolean = false) {
    FILE_SEARCH("파일 이름 검색", "v1.1"),
    DOC_SEARCH("문서 안 검색", "v1.1"),
    TEXT_MODE("글자 모드", "v1.7"),
    NIGHT("야간 모드", "v1.1"),
    BOOKMARK("북마크", "v1.1"),
    TTS("읽어주기", "v1.7"),
    ZOOM_LOCK("배율 고정", "v1.1"),
    ROTATE("회전", "v1.1"),
    PRINT("인쇄", "v1.1"),
    SHARE("공유", "v1.1");

    val message: String
        get() = "$title: 추후 개발 예정 기능입니다. ($plannedVersion)"
}

data class DocFile(
    val id: String,
    val name: String,
    val size: Long,
    val modified: Long,
    val format: DocFormat?,
    /** 폴더(폴더 보기에서만) */
    val isDir: Boolean = false,
    /** 폴더 보기 맨 위 '위 폴더로' 줄 */
    val isUp: Boolean = false
) {
    val isUri: Boolean get() = id.startsWith("content://")
}

object Ui {
    /** 강조 색 목록: (이름, 설정값, 테마, 미리보기 색) */
    val ACCENTS = listOf(
        Triple("초록", "Green", R.style.Theme_AllViewer_Green) to 0xFF2E7D32.toInt(),
        Triple("빨강", "Red", R.style.Theme_AllViewer_Red) to 0xFFD32F2F.toInt(),
        Triple("파랑", "Blue", R.style.Theme_AllViewer_Blue) to 0xFF1E6FD9.toInt(),
        Triple("남색", "Navy", R.style.Theme_AllViewer_Navy) to 0xFF12355B.toInt(),
        Triple("주황", "Orange", R.style.Theme_AllViewer_Orange) to 0xFFEF6C00.toInt(),
        Triple("보라", "Purple", R.style.Theme_AllViewer_Purple) to 0xFF7B3FBF.toInt()
    )
    val THEMES = listOf("휴대폰 설정 따라가기", "라이트 (밝게)", "다크 (어둡게)")

    /** 시스템 글자 크기가 과도하게 커도(1.5~2.0배) 버튼·메뉴 UI가 겹치거나 잘리지 않도록 최대 배율을 제한한다. */
    fun wrapFontScale(base: Context, maxScale: Float = 1.25f): Context {
        val cfg = base.resources.configuration
        if (cfg.fontScale <= maxScale) return base
        val next = Configuration(cfg)
        next.fontScale = maxScale
        return base.createConfigurationContext(next)
    }

    /** super.onCreate 전에 부른다: 다크/라이트와 강조 색 적용 */
    fun applyTheme(a: Activity) {
        val mode = when (Prefs.theme(a)) {
            1 -> AppCompatDelegate.MODE_NIGHT_NO
            2 -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        if (AppCompatDelegate.getDefaultNightMode() != mode) AppCompatDelegate.setDefaultNightMode(mode)
        val acc = ACCENTS.firstOrNull { it.first.second == Prefs.accent(a) } ?: ACCENTS[0]
        a.setTheme(acc.first.third)
    }

    fun accentName(c: Context): String = (ACCENTS.firstOrNull { it.first.second == Prefs.accent(c) } ?: ACCENTS[0]).first.first

    fun primary(c: Context): Int {
        val tv = TypedValue()
        c.theme.resolveAttribute(android.R.attr.colorPrimary, tv, true)
        return tv.data
    }

    fun isNight(c: Context): Boolean =
        (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    fun toast(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    /** 화면 끝까지 그리기(안드로이드 15 이상 기본) 대응: 위 막대·아래 막대에 시스템 막대 높이만큼 여백을 준다. */
    fun setupEdges(activity: Activity, root: View, top: View, bottom: View, side: Boolean = false) {
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        val controller = WindowInsetsControllerCompat(activity.window, root)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = !side && !isNight(activity)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val s = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            if (side) {
                // 가로 화면: 왼쪽 띠·가운데 목록·오른쪽 띠가 나란히 있으므로 바깥 둘레 전체에 여백을 준다.
                v.setPadding(s.left, s.top, s.right, s.bottom)
                return@setOnApplyWindowInsetsListener WindowInsetsCompat.CONSUMED
            }
            v.setPadding(s.left, 0, s.right, 0)
            top.setPadding(top.paddingLeft, s.top, top.paddingRight, top.paddingBottom)
            bottom.setPadding(bottom.paddingLeft, bottom.paddingTop, bottom.paddingRight, s.bottom)
            WindowInsetsCompat.CONSUMED
        }
    }
}

/** 메뉴 판(대화창)도 화면 끝까지 그리기 */
object WindowCompatHelper {
    fun edge(w: android.view.Window) {
        WindowCompat.setDecorFitsSystemWindows(w, false)
        w.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
        w.addFlags(
            android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
        )
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            w.attributes = w.attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        w.statusBarColor = android.graphics.Color.TRANSPARENT
        w.navigationBarColor = android.graphics.Color.TRANSPARENT
    }
}
