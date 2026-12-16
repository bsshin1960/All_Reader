package com.roc.allviewer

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
                    callback.onWriteFailed(e.message)
                }
            }
        }, null)
    }
}
