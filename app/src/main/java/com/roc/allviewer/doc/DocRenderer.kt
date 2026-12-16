package com.roc.allviewer.doc

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * 문서 모델을 PDF 쪽으로 그린다(글자는 벡터라 5000% 확대에도 선명).
 * 단위: pt (PdfDocument 의 캔버스 단위).
 */
class DocRenderer(private val model: DocModel) {

    private val doc = PdfDocument()
    private var page: PdfDocument.Page? = null
    private var canvas: Canvas? = null
    private var pageNo = 0
    private var pageW = 595
    private var pageH = 842
    private val margin = 42f
    private var y = 0f
    private val baseSize = 11f

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1F2430.toInt()
        textSize = baseSize
        typeface = Typeface.DEFAULT
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF9AA6B8.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 0.5f
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /** 제목(목차): 쪽 번호(0부터), 단계, 제목 */
    val outline = ArrayList<Triple<Int, Int, String>>()

    /** 쪽마다 그린 글자(길게 눌러 복사할 때 쓴다). */
    private val pageTexts = ArrayList<StringBuilder>()

    private fun rec(t: CharSequence) {
        pageTexts.lastOrNull()?.append(t)
    }

    private val contentW: Float get() = pageW - margin * 2
    private val bottom: Float get() = pageH - margin

    /** PDF 를 만들고, 쪽별 글자 목록을 돌려준다. */
    fun render(out: File): List<String> {
        try {
            if (model.isSlides) renderSlides() else renderFlow()
            if (pageNo == 0) {
                newPage()
                y = drawLayout(layout(Para.of("(내용이 없습니다)"), contentW, 1f), margin, y)
            }
            finishPage()
            FileOutputStream(out).use { doc.writeTo(it) }
            return pageTexts.map { it.toString() }
        } finally {
            doc.close()
        }
    }

    // ---------------- 쪽 관리 ----------------

    private fun newPage() {
        finishPage()
        pageNo++
        val info = PdfDocument.PageInfo.Builder(pageW, pageH, pageNo).create()
        val p = doc.startPage(info)
        page = p
        canvas = p.canvas
        canvas?.drawColor(Color.WHITE)
        pageTexts.add(StringBuilder())
        y = margin
    }

    private fun finishPage() {
        val p = page ?: return
        doc.finishPage(p)
        page = null
        canvas = null
    }

    private fun ensure(h: Float) {
        if (canvas == null) newPage()
        if (y + h > bottom && y > margin + 0.5f) newPage()
    }

    // ---------------- 글 배치 ----------------

    private fun spannable(p: Para, scale: Float): CharSequence {
        val sb = SpannableStringBuilder()
        val headSize = when (p.heading) {
            1 -> 20f
            2 -> 16f
            3 -> 13.5f
            else -> 0f
        }
        if (p.bullet != null) sb.append(p.bullet).append(" ")
        for (r in p.runs) {
            if (r.text.isEmpty()) continue
            val start = sb.length
            sb.append(r.text)
            val end = sb.length
            val bold = r.bold || p.heading > 0
            if (bold && r.italic) sb.setSpan(StyleSpan(Typeface.BOLD_ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            else if (bold) sb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            else if (r.italic) sb.setSpan(StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (r.underline) sb.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val size = if (headSize > 0f) max(headSize, r.size) else r.size
            if (size > 0f) sb.setSpan(AbsoluteSizeSpan(max(1, (size * scale).toInt()), false), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (r.color != 0) sb.setSpan(ForegroundColorSpan(r.color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (sb.isEmpty()) sb.append(" ")
        return sb
    }

    private fun layout(p: Para, width: Float, scale: Float, paint: TextPaint = textPaint): StaticLayout {
        val text = spannable(p, scale)
        val w = max(8, width.toInt())
        val tp = TextPaint(paint)
        tp.textSize = paint.textSize * scale
        val align = when (p.align) {
            Para.ALIGN_CENTER -> Layout.Alignment.ALIGN_CENTER
            Para.ALIGN_RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        val b = StaticLayout.Builder.obtain(text, 0, text.length, tp, w)
            .setAlignment(align)
            .setLineSpacing(0f, 1.25f)
            .setIncludePad(false)
        if (p.align == Para.ALIGN_JUSTIFY) b.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
        return b.build()
    }

    /** 긴 문단은 줄 단위로 여러 쪽에 나눠 그린다. */
    private fun drawLayout(l: StaticLayout, x: Float, startY: Float): Float {
        var line = 0
        var yy = startY
        while (line < l.lineCount) {
            if (canvas == null) newPage()
            var avail = bottom - yy
            if (avail < (l.getLineBottom(line) - l.getLineTop(line)) && yy > margin + 0.5f) {
                newPage()
                yy = margin
                avail = bottom - yy
            }
            var last = line
            while (last + 1 < l.lineCount && l.getLineBottom(last + 1) - l.getLineTop(line) <= avail) last++
            val top = l.getLineTop(line).toFloat()
            val bot = l.getLineBottom(last).toFloat()
            val c = canvas ?: return yy
            c.save()
            c.translate(x, yy - top)
            c.clipRect(0f, top, l.width.toFloat(), bot)
            l.draw(c)
            c.restore()
            rec(l.text.subSequence(l.getLineStart(line), l.getLineEnd(last)))
            yy += bot - top
            line = last + 1
            if (line < l.lineCount) {
                newPage()
                yy = margin
            }
        }
        return yy
    }

    // ---------------- 흐름 문서(Word·HWP·Excel) ----------------

    private fun renderFlow() {
        if (model.landscape) {
            pageW = 842
            pageH = 595
        }
        newPage()
        for (b in model.blocks) {
            when (b) {
                is ParaBlock -> paragraph(b.para)
                is TableBlock -> table(b)
                is ImageBlock -> image(b)
                is PageBreakBlock -> if (y > margin + 0.5f) newPage()
            }
        }
    }

    private fun paragraph(p: Para) {
        val indent = min(p.indent, contentW * 0.4f)
        val l = layout(p, contentW - indent, 1f)
        val before = if (p.heading > 0) 8f else 0f
        if (canvas == null) newPage()
        if (y > margin + 0.5f) y += before
        if (p.heading > 0) {
            if (y + min(l.height.toFloat(), 40f) > bottom && y > margin + 0.5f) newPage()
            val t = p.text.trim()
            if (t.isNotEmpty()) outline.add(Triple(pageNo - 1, p.heading - 1, t.take(80)))
        }
        y = drawLayout(l, margin + indent, y)
        rec("\n")
        y += if (p.heading > 0) 6f else 4f
    }

    private fun image(b: ImageBlock) {
        val bmp = decode(b.data) ?: return
        var w = if (b.widthPt > 1f) b.widthPt else bmp.width * 0.75f
        var h = if (b.heightPt > 1f) b.heightPt else bmp.height * 0.75f
        val maxH = pageH - margin * 2
        val s = min(1f, min(contentW / w, maxH / h))
        w *= s
        h *= s
        ensure(h)
        canvas?.drawBitmap(bmp, null, RectF(margin, y, margin + w, y + h), bmpPaint)
        y += h + 6f
    }

    private fun decode(data: ByteArray): Bitmap? = try {
        val o = BitmapFactory.Options()
        o.inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(data, 0, data.size, o)
        var sample = 1
        while (o.outWidth / sample > 2400 || o.outHeight / sample > 2400) sample *= 2
        val o2 = BitmapFactory.Options()
        o2.inSampleSize = sample
        BitmapFactory.decodeByteArray(data, 0, data.size, o2)
    } catch (t: Throwable) {
        null
    }

    private val gridPaint = Paint().apply {
        color = 0xFFD5DAE1.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 0.4f
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.9f
    }

    private fun table(t: TableBlock) {
        val cols = t.rows.maxOfOrNull { it.size } ?: 0
        if (cols == 0) return
        val pad = 3f
        var scale = 1f
        val widths: FloatArray
        val given = t.colWidths
        if (given != null && given.size >= cols) {
            val total = given.take(cols).sum()
            scale = if (total > contentW) max(0.35f, contentW / total) else 1f
            widths = FloatArray(cols) { given[it] * scale }
        } else {
            // 칸 폭: 글 길이에 맞춰 계산한 뒤 쪽 폭에 맞춘다.
            val natural = FloatArray(cols) { 24f }
            val measure = TextPaint(textPaint)
            for (row in t.rows) {
                for ((c, cell) in row.withIndex()) {
                    var longest = 0f
                    for (line in cell.text.split('\n')) longest = max(longest, measure.measureText(line.take(80)))
                    natural[c] = max(natural[c], min(longest + pad * 2 + 2f, 260f))
                }
            }
            val total = natural.sum()
            if (total <= contentW) {
                val extra = (contentW - total) / cols
                widths = FloatArray(cols) { natural[it] + if (cols > 1 && total < contentW * 0.6f) 0f else extra }
            } else {
                scale = max(0.3f, contentW / total)
                val minW = 18f * scale
                val w = FloatArray(cols) { max(minW, natural[it] * scale) }
                val f = contentW / w.sum()
                widths = FloatArray(cols) { w[it] * f }
            }
        }
        val tableW = widths.sum()
        val head = t.rows.take(t.headRows)
        for ((ri, row) in t.rows.withIndex()) {
            val m = measureRow(row, cols, widths, scale, pad)
            val rowH = m.second
            if (canvas == null) newPage()
            if (y + rowH > bottom && y > margin + 0.5f) {
                newPage()
                // 쪽이 바뀌면 머리 줄(A·B·C)을 다시 그린다
                if (ri >= t.headRows) for (hr in head) {
                    val hm = measureRow(hr, cols, widths, scale, pad)
                    drawRow(t, hr, cols, widths, hm.first, hm.second, pad, tableW, false)
                }
            }
            drawRow(t, row, cols, widths, m.first, rowH, pad, tableW, true)
        }
        y += 8f
    }

    private fun measureRow(row: List<Cell>, cols: Int, widths: FloatArray, scale: Float, pad: Float): Pair<List<StaticLayout?>, Float> {
        val layouts = ArrayList<StaticLayout?>()
        var rowH = 0f
        for (c in 0 until cols) {
            val cell = row.getOrNull(c)
            if (cell == null || cell.paras.isEmpty() || cell.text.isEmpty()) {
                layouts.add(null)
                continue
            }
            val al = if (cell.align >= 0) cell.align else if (cell.alignRight) Para.ALIGN_RIGHT else Para.ALIGN_LEFT
            val p = Para(align = al)
            for ((i, para) in cell.paras.withIndex()) {
                if (i > 0) p.runs.add(Run("\n"))
                for (r in para.runs) p.runs.add(if (cell.bold) Run(r.text, true, r.italic, r.underline, r.size, r.color) else r)
            }
            val w = if (cell.noWrap) max(widths[c] - pad * 2, 2000f * scale) else widths[c] - pad * 2
            val l = layout(p, if (cell.noWrap && al == Para.ALIGN_LEFT) w else widths[c] - pad * 2, scale)
            layouts.add(l)
            rowH = max(rowH, if (cell.noWrap && !cell.text.contains('\n')) l.getLineBottom(0).toFloat() else l.height.toFloat())
        }
        rowH = min(max(rowH + pad * 2, 12f * scale + pad * 2), pageH - margin * 2)
        return Pair(layouts, rowH)
    }

    private fun drawRow(
        t: TableBlock, row: List<Cell>, cols: Int, widths: FloatArray, layouts: List<StaticLayout?>,
        rowH: Float, pad: Float, tableW: Float, record: Boolean
    ) {
        val c = canvas ?: return
        var x = margin
        val lefts = FloatArray(cols)
        for (ci in 0 until cols) {
            lefts[ci] = x
            val cell = row.getOrNull(ci)
            val rect = RectF(x, y, x + widths[ci], y + rowH)
            if (cell != null && cell.fill != 0) {
                fillPaint.color = cell.fill
                c.drawRect(rect, fillPaint)
            }
            if (t.grid) c.drawRect(rect, if (t.lightGrid) gridPaint else linePaint)
            x += widths[ci]
        }
        for (ci in 0 until cols) {
            val l = layouts[ci] ?: continue
            val cell = row.getOrNull(ci)
            val x0 = lefts[ci]
            c.save()
            // 엑셀: 왼쪽 정렬 글은 비어 있는 오른쪽 칸으로 넘쳐 보이게
            var right = x0 + widths[ci]
            if (cell != null && cell.noWrap) {
                var k = ci + 1
                while (k < cols && layouts[k] == null && right - x0 < l.getLineWidth(0) + pad * 2) {
                    right += widths[k]; k++
                }
            }
            c.clipRect(x0, y, right, y + rowH)
            c.translate(x0 + pad, y + pad)
            l.draw(c)
            c.restore()
        }
        for (ci in 0 until cols) {
            val cell = row.getOrNull(ci) ?: continue
            if (cell.borders == 0) continue
            borderPaint.color = cell.borderColor
            val l = lefts[ci]; val r = l + widths[ci]; val b = y + rowH
            if (cell.borders and 1 != 0) c.drawLine(l, y, l, b, borderPaint)
            if (cell.borders and 2 != 0) c.drawLine(l, y, r, y, borderPaint)
            if (cell.borders and 4 != 0) c.drawLine(r, y, r, b, borderPaint)
            if (cell.borders and 8 != 0) c.drawLine(l, b, r, b, borderPaint)
        }
        if (record) rec(row.joinToString("\t") { it.text.replace('\n', ' ') } + "\n")
        if (!t.grid) c.drawLine(margin, y + rowH, margin + tableW, y + rowH, linePaint)
        y += rowH
    }

    // ---------------- 슬라이드(PPT) ----------------

    private fun renderSlides() {
        pageW = max(100, model.slideW.toInt())
        pageH = max(100, model.slideH.toInt())
        for (s in model.slides) {
            newPage()
            val c = canvas ?: continue
            for (sh in s.shapes) {
                val rect = RectF(sh.x, sh.y, sh.x + sh.w, sh.y + sh.h)
                if (sh.fill != 0) {
                    fillPaint.color = sh.fill
                    c.drawRect(rect, fillPaint)
                }
                if (sh.border != 0) {
                    linePaint.color = sh.border
                    c.drawRect(rect, linePaint)
                    linePaint.color = 0xFF9AA6B8.toInt()
                }
                val img = sh.image
                if (img != null) {
                    decode(img)?.let { c.drawBitmap(it, null, rect, bmpPaint) }
                    continue
                }
                if (sh.paras.isEmpty()) continue
                var yy = sh.y + 4f
                c.save()
                c.clipRect(0f, 0f, pageW.toFloat(), pageH.toFloat())
                for (p in sh.paras) {
                    val l = layout(p, sh.w - 8f, 1f)
                    c.save()
                    c.translate(sh.x + 4f, yy)
                    l.draw(c)
                    c.restore()
                    rec(p.text + "\n")
                    yy += l.height + 2f
                }
                c.restore()
            }
        }
    }
}
