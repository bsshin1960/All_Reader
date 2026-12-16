package com.roc.allviewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import io.legere.pdfiumandroid.PdfDocument
import io.legere.pdfiumandroid.PdfPage
import io.legere.pdfiumandroid.PdfPasswordException
import io.legere.pdfiumandroid.PdfiumCore
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 쪽 안의 링크(쪽 좌표: 왼쪽 위 원점, PDF 점 단위) */
class PageLink(val rect: RectF, val destPage: Int?, val uri: String?)

/** 목차 한 줄 */
class TocItem(val title: String, val page: Int, val depth: Int)

/**
 * 쪽을 그리는 엔진. 모든 호출은 PdfDocumentView 의 한 작업 스레드에서만 한다.
 * - PdfiumEngine: 새 PDF 엔진(모든 휴대폰에서 암호·목차·링크·글자 찾기)
 * - AndroidPdfEngine: 안드로이드 기본 PDF 엔진(새 엔진을 못 쓸 때 대신)
 * - ImageEngine: 그림 원본 부분 읽기
 */
interface PageEngine {
    val pageCount: Int
    val kind: String
    fun width(i: Int): Float
    fun height(i: Int): Float
    /** bmp 에 그린다. s = 화면 화소 / 쪽 점, (ox, oy) = bmp 왼쪽 위의 쪽 안 화면 좌표 */
    fun render(i: Int, bmp: Bitmap, s: Float, ox: Float, oy: Float)
    fun text(i: Int): String? = null
    /** 찾기(못 하면 null) */
    fun search(q: String, cancelled: () -> Boolean): List<PdfDocumentView.Hit>? = null
    fun links(i: Int): List<PageLink> = emptyList()
    fun toc(): List<TocItem> = emptyList()
    val supportsText: Boolean get() = false
    fun close()
}

/** 새 PDF 엔진(pdfium) */
class PdfiumEngine private constructor(
    private val core: PdfiumCore,
    private val doc: PdfDocument,
    private val fd: ParcelFileDescriptor
) : PageEngine {
    override val kind = "pdfium"
    override val pageCount: Int = doc.getPageCount()
    private val ws = FloatArray(pageCount)
    private val hs = FloatArray(pageCount)

    /** 최근에 연 쪽 몇 개를 열어 둔다(다시 여는 시간 절약) */
    private val open = object : LinkedHashMap<Int, PdfPage>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, PdfPage>?): Boolean {
            if (size > 6) {
                try { eldest?.value?.close() } catch (e: Throwable) {}
                return true
            }
            return false
        }
    }

    init {
        for (i in 0 until pageCount) {
            val p = page(i)
            ws[i] = max(1f, p.getPageWidthPoint().toFloat())
            hs[i] = max(1f, p.getPageHeightPoint().toFloat())
        }
    }

    companion object {
        /** 암호가 필요하면 PdfPasswordException 을 그대로 던진다. */
        fun open(c: Context, fd: ParcelFileDescriptor, password: String?): PdfiumEngine {
            val core = PdfiumCore(c)
            val doc = core.newDocument(fd, password)
            return PdfiumEngine(core, doc, fd)
        }

        fun isPasswordError(t: Throwable): Boolean = t is PdfPasswordException
    }

    private fun page(i: Int): PdfPage = open[i] ?: doc.openPage(i).also { open[i] = it }

    override fun width(i: Int) = ws[i]
    override fun height(i: Int) = hs[i]
    override val supportsText = true

    override fun render(i: Int, bmp: Bitmap, s: Float, ox: Float, oy: Float) {
        val dw = (ws[i] * s).roundToInt().coerceAtLeast(1)
        val dh = (hs[i] * s).roundToInt().coerceAtLeast(1)
        page(i).renderPageBitmap(
            bmp, -ox.roundToInt(), -oy.roundToInt(), dw, dh,
            renderAnnot = true, textMask = false,
            canvasColor = 0xFFFFFFFF.toInt(), pageBackgroundColor = 0xFFFFFFFF.toInt()
        )
    }

    override fun text(i: Int): String? {
        val tp = page(i).openTextPage()
        try {
            val n = tp.textPageCountChars()
            if (n <= 0) return ""
            return tp.textPageGetText(0, n)
        } finally {
            tp.close()
        }
    }

    override fun search(q: String, cancelled: () -> Boolean): List<PdfDocumentView.Hit> {
        val out = ArrayList<PdfDocumentView.Hit>()
        for (i in 0 until pageCount) {
            if (cancelled()) break
            val tp = page(i).openTextPage()
            try {
                val fr = tp.findStart(q, emptySet(), 0) ?: continue
                try {
                    var guard = 0
                    while (fr.findNext() && guard++ < 2000) {
                        val idx = fr.getSchResultIndex()
                        val cnt = fr.getSchCount()
                        val nr = tp.textPageCountRects(idx, cnt)
                        var u: RectF? = null
                        for (k in 0 until max(0, nr)) {
                            val r = tp.textPageGetRect(k) ?: continue
                            val d = toDisplay(i, r)
                            if (u == null) u = d else u.union(d)
                        }
                        if (u != null) out.add(PdfDocumentView.Hit(i, u))
                    }
                } finally {
                    fr.closeFind()
                }
            } finally {
                tp.close()
            }
        }
        return out
    }

    /** PDF 좌표(아래가 원점) → 화면용 쪽 좌표(위가 원점) */
    private fun toDisplay(i: Int, r: RectF): RectF {
        val h = hs[i]
        val l = min(r.left, r.right); val rr = max(r.left, r.right)
        val t = max(r.top, r.bottom); val b = min(r.top, r.bottom)
        return RectF(l, h - t, rr, h - b)
    }

    override fun links(i: Int): List<PageLink> = try {
        page(i).getPageLinks().map { PageLink(toDisplay(i, it.bounds), it.destPageIdx, it.uri) }
    } catch (e: Throwable) {
        emptyList()
    }

    override fun toc(): List<TocItem> {
        val out = ArrayList<TocItem>()
        fun walk(list: List<PdfDocument.Bookmark>, depth: Int) {
            for (b in list) {
                out.add(TocItem(b.title ?: "(제목 없음)", b.pageIdx.toInt().coerceIn(0, max(0, pageCount - 1)), depth))
                if (b.children.isNotEmpty() && depth < 6) walk(b.children, depth + 1)
            }
        }
        try {
            walk(doc.getTableOfContents(), 0)
        } catch (e: Throwable) {
        }
        return out
    }

    override fun close() {
        try {
            for (p in open.values) p.close()
            open.clear()
            doc.close()
        } catch (e: Throwable) {
        }
        try { fd.close() } catch (e: Throwable) {}
    }
}

/** 안드로이드 기본 PDF 엔진(대신 쓰는 엔진) */
class AndroidPdfEngine(private val fd: ParcelFileDescriptor) : PageEngine {
    private val r = PdfRenderer(fd)
    override val kind = "android"
    override val pageCount = r.pageCount
    private val ws = FloatArray(pageCount)
    private val hs = FloatArray(pageCount)

    init {
        for (i in 0 until pageCount) {
            val p = r.openPage(i)
            ws[i] = max(1f, p.width.toFloat()); hs[i] = max(1f, p.height.toFloat())
            p.close()
        }
    }

    override fun width(i: Int) = ws[i]
    override fun height(i: Int) = hs[i]
    override val supportsText: Boolean get() = Build.VERSION.SDK_INT >= 35

    override fun render(i: Int, bmp: Bitmap, s: Float, ox: Float, oy: Float) {
        val m = Matrix()
        m.setScale(s, s)
        m.postTranslate(-ox, -oy)
        val p = r.openPage(i)
        try {
            p.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        } finally {
            p.close()
        }
    }

    override fun text(i: Int): String? {
        if (Build.VERSION.SDK_INT < 35) return null
        val p = r.openPage(i)
        try {
            return p.textContents.joinToString("\n") { it.text }
        } finally {
            p.close()
        }
    }

    override fun search(q: String, cancelled: () -> Boolean): List<PdfDocumentView.Hit>? {
        if (Build.VERSION.SDK_INT < 35) return null
        val out = ArrayList<PdfDocumentView.Hit>()
        for (i in 0 until pageCount) {
            if (cancelled()) break
            val p = r.openPage(i)
            try {
                for (m in p.searchText(q)) {
                    val b = m.bounds
                    if (b.isEmpty()) continue
                    val u = RectF(b[0])
                    for (k in 1 until b.size) u.union(b[k])
                    out.add(PdfDocumentView.Hit(i, u))
                }
            } finally {
                p.close()
            }
        }
        return out
    }

    override fun close() {
        try { r.close() } catch (e: Throwable) {}
        try { fd.close() } catch (e: Throwable) {}
    }
}

/** 그림(원본 부분 읽기) */
class ImageEngine(val img: ImageSource) : PageEngine {
    override val kind = "image"
    override val pageCount = 1
    override fun width(i: Int) = img.width.toFloat()
    override fun height(i: Int) = img.height.toFloat()
    override fun render(i: Int, bmp: Bitmap, s: Float, ox: Float, oy: Float) = img.render(bmp, s, ox, oy)
    override fun close() = img.recycle()
}
