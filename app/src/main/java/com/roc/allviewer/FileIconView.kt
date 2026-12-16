package com.roc.allviewer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/** 접힌 모서리가 있는 문서 모양 아이콘(형식 색 + 글자). */
class FileIconView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var color: Int = 0xFFE5383B.toInt()
        set(value) { field = value; invalidate() }
    var label: String = "PDF"
        set(value) { field = value; invalidate() }
    /** true 면 흰 테두리 아이콘(색 카드 위에 쓸 때) */
    var outline: Boolean = false
        set(value) { field = value; invalidate() }

    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fold = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        color = Color.WHITE
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val foldPath = Path()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val dw = min(w, h * 0.82f)
        val left = (w - dw) / 2f
        val r = dw * 0.12f
        val f = dw * 0.32f
        val rect = RectF(left, 0f, left + dw, h)

        path.reset()
        path.moveTo(rect.left + r, rect.top)
        path.lineTo(rect.right - f, rect.top)
        path.lineTo(rect.right, rect.top + f)
        path.lineTo(rect.right, rect.bottom - r)
        path.quadTo(rect.right, rect.bottom, rect.right - r, rect.bottom)
        path.lineTo(rect.left + r, rect.bottom)
        path.quadTo(rect.left, rect.bottom, rect.left, rect.bottom - r)
        path.lineTo(rect.left, rect.top + r)
        path.quadTo(rect.left, rect.top, rect.left + r, rect.top)
        path.close()

        foldPath.reset()
        foldPath.moveTo(rect.right - f, rect.top)
        foldPath.lineTo(rect.right - f, rect.top + f * 0.8f)
        foldPath.quadTo(rect.right - f, rect.top + f, rect.right - f * 0.8f, rect.top + f)
        foldPath.lineTo(rect.right, rect.top + f)
        foldPath.close()

        if (outline) {
            body.style = Paint.Style.FILL
            body.color = 0x33FFFFFF
            canvas.drawPath(path, body)
            body.style = Paint.Style.STROKE
            body.strokeWidth = dw * 0.06f
            body.color = Color.WHITE
            canvas.drawPath(path, body)
            fold.color = 0x88FFFFFF.toInt()
        } else {
            body.style = Paint.Style.FILL
            body.color = color
            canvas.drawPath(path, body)
            fold.color = 0x55FFFFFF
        }
        canvas.drawPath(foldPath, fold)

        // 글 줄 무늬
        line.color = if (outline) 0x99FFFFFF.toInt() else 0x66FFFFFF
        line.strokeWidth = h * 0.035f
        line.strokeCap = Paint.Cap.ROUND
        val lx0 = rect.left + dw * 0.2f
        val lx1 = rect.right - dw * 0.42f
        canvas.drawLine(lx0, h * 0.2f, lx1, h * 0.2f, line)
        canvas.drawLine(lx0, h * 0.32f, lx1 + dw * 0.2f, h * 0.32f, line)

        text.textSize = when {
            label.length >= 4 -> dw * 0.24f
            label.length == 3 -> dw * 0.3f
            else -> dw * 0.38f
        }
        canvas.drawText(label, rect.centerX(), h * 0.78f, text)
    }
}
