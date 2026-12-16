package com.roc.allviewer.doc

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 그림 파일(JPG·PNG·GIF·BMP·WEBP)을 한 쪽짜리 PDF 로 만든다.
 * 쪽 크기 = 그림 비율 그대로, 사진의 회전 정보(EXIF)를 반영한다. GIF 는 첫 장면을 보여 준다.
 */
object ImageRenderer {
    private const val MAX_SIDE = 4096

    fun render(src: File, out: File) {
        val bmp = decode(src) ?: throw DocException("그림 파일을 읽을 수 없습니다. 손상되었거나 지원하지 않는 그림입니다.")
        // 쪽 폭을 595pt(A4 폭)로 두고 높이는 그림 비율로 정한다. 쪽 높이는 PDF 한계(14400pt) 안으로.
        val pw = 595
        val ph = (pw * bmp.height.toFloat() / bmp.width).roundToInt().coerceIn(20, 14000)
        val doc = PdfDocument()
        try {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(pw, ph, 1).create())
            val c: Canvas = page.canvas
            c.drawColor(Color.WHITE)
            c.drawBitmap(bmp, null, RectF(0f, 0f, pw.toFloat(), ph.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            doc.finishPage(page)
            FileOutputStream(out).use { doc.writeTo(it) }
        } finally {
            doc.close()
            bmp.recycle()
        }
    }

    private fun decode(f: File): Bitmap? {
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                val source = ImageDecoder.createSource(f)
                return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    var s = 1
                    while (info.size.width / s > MAX_SIDE || info.size.height / s > MAX_SIDE) s *= 2
                    decoder.setTargetSampleSize(s)
                }
            } catch (t: Throwable) {
                // 아래 옛 방식으로 다시 시도
            }
        }
        return try {
            val o = BitmapFactory.Options()
            o.inJustDecodeBounds = true
            BitmapFactory.decodeFile(f.absolutePath, o)
            var s = 1
            while (o.outWidth / s > MAX_SIDE || o.outHeight / s > MAX_SIDE) s *= 2
            val o2 = BitmapFactory.Options()
            o2.inSampleSize = s
            val b = BitmapFactory.decodeFile(f.absolutePath, o2) ?: return null
            val deg = try {
                when (ExifInterface(f.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } catch (e: Exception) {
                0f
            }
            if (deg == 0f) b else {
                val m = Matrix()
                m.postRotate(deg)
                Bitmap.createBitmap(b, 0, 0, max(1, b.width), max(1, b.height), m, true)
            }
        } catch (t: Throwable) {
            null
        }
    }
}
