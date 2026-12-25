package com.bf.allreader

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/** 앱 설정(설정 화면의 스위치들). */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("allreader", Context.MODE_PRIVATE)

    fun night(c: Context) = sp(c).getBoolean("night", false)
    fun setNight(c: Context, v: Boolean) = sp(c).edit().putBoolean("night", v).apply()

    /** 화면 표시 방식: true = 전체화면(기본·가득 채움), false = 일반화면(원본 전체 표시) */
    fun fullDisplay(c: Context) = sp(c).getBoolean("fullDisplay", true)
    fun setFullDisplay(c: Context, v: Boolean) = sp(c).edit().putBoolean("fullDisplay", v).apply()

    /** 가로·세로 비율 자유 변형(동영상·이미지 두 손가락 수직/수평 ±10° 핀치, 기본값: 꺼짐) */
    fun freeStretch(c: Context) = sp(c).getBoolean("freeStretch", false)
    fun setFreeStretch(c: Context, v: Boolean) = sp(c).edit().putBoolean("freeStretch", v).apply()

    fun keepOn(c: Context) = sp(c).getBoolean("keepOn", true)
    fun setKeepOn(c: Context, v: Boolean) = sp(c).edit().putBoolean("keepOn", v).apply()

    fun resume(c: Context) = sp(c).getBoolean("resume", true)
    fun setResume(c: Context, v: Boolean) = sp(c).edit().putBoolean("resume", v).apply()

    /** 0 = 휴대폰 설정, 1 = 라이트, 2 = 다크 */
    fun theme(c: Context) = sp(c).getInt("theme", 0)
    fun setTheme(c: Context, v: Int) = sp(c).edit().putInt("theme", v).apply()

    fun accent(c: Context) = sp(c).getString("accent", "Green") ?: "Green"
    fun setAccent(c: Context, v: String) = sp(c).edit().putString("accent", v).apply()

    /** 0 = 최근 수정순, 1 = 이름순, 2 = 크기순 */
    fun sort(c: Context) = sp(c).getInt("sort", 0)
    fun setSort(c: Context, v: Int) = sp(c).edit().putInt("sort", v).apply()

    /** 0 = 홈, 1 = 최근, 2 = 즐겨찾기 */
    fun startTab(c: Context) = sp(c).getInt("start", 0)
    fun setStartTab(c: Context, v: Int) = sp(c).edit().putInt("start", v).apply()

    /** AI 선명하게(그림) 기본값: 꺼짐 */
    fun ai(c: Context) = sp(c).getBoolean("ai", false)
    fun setAi(c: Context, v: Boolean) = sp(c).edit().putBoolean("ai", v).apply()
    /** 슬라이드(한 장씩) 보기 — PPT 는 늘 켜짐 */
    fun slide(c: Context) = sp(c).getBoolean("slide", false)
    fun setSlide(c: Context, v: Boolean) = sp(c).edit().putBoolean("slide", v).apply()
    /** 글자 모드 글자 크기(sp) */
    fun textSize(c: Context) = sp(c).getFloat("textSize", 20f)
    fun setTextSize(c: Context, v: Float) = sp(c).edit().putFloat("textSize", v).apply()
    /** 읽어 주기 속도 */
    fun ttsSpeed(c: Context) = sp(c).getFloat("ttsSpeed", 1.0f)
    fun setTtsSpeed(c: Context, v: Float) = sp(c).edit().putFloat("ttsSpeed", v).apply()
    /** 가로 화면 두 쪽 보기 */
    fun spread(c: Context) = sp(c).getBoolean("spread", false)
    fun setSpread(c: Context, v: Boolean) = sp(c).edit().putBoolean("spread", v).apply()

    fun lockDefault(c: Context) = sp(c).getBoolean("lock", false)
    fun setLockDefault(c: Context, v: Boolean) = sp(c).edit().putBoolean("lock", v).apply()

    /** 최초 실행 시 '연결할 파일 형식 선택' 창을 표시했는지 여부 */
    fun formatPromptShown(c: Context) = sp(c).getBoolean("fmtPromptShown", false)
    fun setFormatPromptShown(c: Context, v: Boolean) = sp(c).edit().putBoolean("fmtPromptShown", v).apply()

    /** 외부 연결 및 기본 허용 파일 형식 집합 (기본값: 전체 선택) */
    fun enabledFormats(c: Context): Set<DocFormat> {
        val raw = sp(c).getStringSet("enabledFormats", null)
            ?: return DocFormat.entries.toSet()
        return raw.mapNotNull { n -> DocFormat.entries.firstOrNull { it.name == n } }.toSet()
    }

    fun setEnabledFormats(c: Context, formats: Set<DocFormat>) {
        sp(c).edit().putStringSet("enabledFormats", formats.map { it.name }.toSet()).apply()
        applyFormatAliases(c, formats)
    }

    /** 선택된 형식만 외부 앱 '연결 프로그램' 목록에 나타나도록 activity-alias 활성/비활성 적용 */
    fun applyFormatAliases(c: Context, enabled: Set<DocFormat>) {
        val pm = c.packageManager
        val pkg = c.packageName
        val map = mapOf(
            DocFormat.PDF to "$pkg.AliasPdf",
            DocFormat.WORD to "$pkg.AliasWord",
            DocFormat.PPT to "$pkg.AliasPpt",
            DocFormat.EXCEL to "$pkg.AliasExcel",
            DocFormat.HWP to "$pkg.AliasHwp",
            DocFormat.IMG to "$pkg.AliasImg",
            DocFormat.AUDIO to "$pkg.AliasAudio",
            DocFormat.VIDEO to "$pkg.AliasVideo",
            DocFormat.TXT to "$pkg.AliasTxt"
        )
        for ((fmt, cls) in map) {
            val state = if (fmt in enabled)
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            try {
                pm.setComponentEnabledSetting(
                    android.content.ComponentName(pkg, cls),
                    state,
                    android.content.pm.PackageManager.DONT_KILL_APP
                )
            } catch (_: Exception) {
            }
        }
    }

    /** 문서마다 마지막으로 본 쪽·배율 */
    fun lastPos(c: Context, key: String): Pair<Int, Float>? {
        val v = sp(c).getString("pos_$key", null) ?: return null
        val a = v.split('|')
        return try { Pair(a[0].toInt(), a[1].toFloat()) } catch (e: Exception) { null }
    }

    fun saveLastPos(c: Context, key: String, page: Int, zoom: Float) =
        sp(c).edit().putString("pos_$key", "$page|$zoom").apply()

    /** 문서마다 북마크한 쪽 번호(0부터) */
    fun bookmarks(c: Context, key: String): MutableList<Int> =
        (sp(c).getStringSet("bm_$key", emptySet()) ?: emptySet())
            .mapNotNull { it.toIntOrNull() }.sorted().toMutableList()

    fun setBookmarks(c: Context, key: String, pages: Collection<Int>) =
        sp(c).edit().putStringSet("bm_$key", pages.map { it.toString() }.toSet()).apply()

    fun clearAll(c: Context) {
        val e = sp(c).edit()
        for (k in sp(c).all.keys) if (k.startsWith("pos_") || k.startsWith("bm_")) e.remove(k)
        e.apply()
    }
}

/** 공유·인쇄 */
object DocShare {
    fun authority(c: Context) = c.packageName + ".files"

    /** 파일 공유(카톡·메일 등). 다른 앱에서 받은 파일은 임시 사본을 만들어 보낸다. */
    fun share(a: Activity, file: File?, uri: Uri?, name: String) {
        try {
            val f = file ?: uri?.let { copyToCache(a, it, name) } ?: run {
                Ui.toast(a, "공유할 파일을 찾을 수 없습니다.")
                return
            }
            val u = FileProvider.getUriForFile(a, authority(a), f)
            val i = Intent(Intent.ACTION_SEND)
            i.type = mime(name)
            i.putExtra(Intent.EXTRA_STREAM, u)
            i.putExtra(Intent.EXTRA_SUBJECT, name)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            a.startActivity(Intent.createChooser(i, "공유하기"))
        } catch (e: Exception) {
            Ui.toast(a, "공유할 수 없습니다.")
        }
    }

    private fun copyToCache(c: Context, uri: Uri, name: String): File? = try {
        val dir = File(c.cacheDir, "share").apply { mkdirs() }
        val f = File(dir, name.replace('/', '_'))
        c.contentResolver.openInputStream(uri)?.use { ins -> FileOutputStream(f).use { ins.copyTo(it) } }
        f
    } catch (e: Exception) {
        null
    }

    fun mime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "pdf" -> "application/pdf"
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xls" -> "application/vnd.ms-excel"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "ppt" -> "application/vnd.ms-powerpoint"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "hwp" -> "application/x-hwp"
        "hwpx" -> "application/hwp+zip"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "webp" -> "image/webp"
        "txt" -> "text/plain"
        else -> "application/octet-stream"
    }

    /** 보이는 PDF(변환된 PDF 포함)를 휴대폰 인쇄 기능으로 보낸다. 프린터 대신 'PDF로 저장'도 고를 수 있다. */
    fun print(a: Activity, pdf: File, name: String, pages: Int) {
        val pm = a.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val jobName = name.substringBeforeLast('.')
        pm.print(jobName, object : PrintDocumentAdapter() {
            override fun onLayout(
                oldAttributes: PrintAttributes?, newAttributes: PrintAttributes,
                cancellationSignal: CancellationSignal?, callback: LayoutResultCallback, extras: Bundle?
            ) {
                if (cancellationSignal?.isCanceled == true) {
                    callback.onLayoutCancelled()
                    return
                }
                val info = PrintDocumentInfo.Builder("$jobName.pdf")
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(if (pages > 0) pages else PrintDocumentInfo.PAGE_COUNT_UNKNOWN)
                    .build()
                callback.onLayoutFinished(info, true)
            }

            override fun onWrite(
                pageRanges: Array<out PageRange>?, destination: ParcelFileDescriptor,
                cancellationSignal: CancellationSignal?, callback: WriteResultCallback
            ) {
                try {
                    FileInputStream(pdf).use { ins ->
                        FileOutputStream(destination.fileDescriptor).use { ins.copyTo(it) }
                    }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: Exception) {
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                }
            }
        }, null)
    }
}

/** 메인 목록에서 파일을 열었을 때 좌/우 스와이프로 앞·뒤 파일을 연속 탐색하기 위한 공용 목록 (방식 1) */
object NavPlaylist {
    @Volatile var items: List<DocFile> = emptyList()
    @Volatile var index: Int = -1

    fun set(list: List<DocFile>, current: DocFile) {
        val playable = list.filter { !it.isDir && !it.isUp && it.format != null && it.format.available }
        items = playable
        index = playable.indexOfFirst { it.id == current.id }
    }

    /** 현재 파일 id로 인덱스 동기화 (없으면 -1) */
    fun syncIndex(currentId: String?): Int {
        if (currentId.isNullOrEmpty() || items.isEmpty()) return -1
        val idx = items.indexOfFirst { it.id == currentId }
        if (idx >= 0) index = idx
        return idx
    }

    /** 외부 앱에서 열었을 때 같은 폴더의 파일 목록으로 폴백 생성 */
    fun ensureFolderFallback(file: File, mediaOnly: Boolean? = null) {
        if (syncIndex(file.absolutePath) >= 0) return
        val parent = file.parentFile ?: return
        val curFmt = DocFormat.fromName(file.name)
        val files = parent.listFiles()
            ?.filter { f ->
                if (!f.isFile) return@filter false
                val fmt = DocFormat.fromName(f.name) ?: return@filter false
                if (!fmt.available) return@filter false
                when (mediaOnly) {
                    true -> fmt.isMedia && (curFmt == null || fmt == curFmt)
                    false -> !fmt.isMedia && (curFmt != DocFormat.IMG || fmt == DocFormat.IMG)
                    null -> true
                }
            }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        val mapped = files.map { f ->
            DocFile(
                id = f.absolutePath,
                name = f.name,
                format = DocFormat.fromName(f.name),
                size = f.length(),
                modified = f.lastModified()
            )
        }
        items = mapped
        index = mapped.indexOfFirst { it.id == file.absolutePath }
    }
}
