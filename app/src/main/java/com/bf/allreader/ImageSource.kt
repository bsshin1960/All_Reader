package com.bf.allreader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.media.ExifInterface
import android.os.Build
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 그림 원본에서 "보이는 부분만" 필요한 해상도로 바로 읽는다(PDF 로 바꾸지 않음).
 * - JPG·PNG·WEBP(·HEIF): BitmapRegionDecoder 로 부분 읽기 → 원본 화소를 버리지 않음
 * - GIF·BMP 등: 원본 전체를 한 번 읽어 그 안에서 잘라 씀
 * - 사진 회전 정보(EXIF)를 반영한 "보이는 방향" 좌표를 쓴다.
 * - 원본보다 크게 확대할 때는 바이큐빅(주변 16점)으로 매끄럽게 키운다.
 */
class ImageSource private constructor(
    private val decoder: BitmapRegionDecoder?,
    private var full: Bitmap?,
    private val rawW: Int,
    private val rawH: Int,
    private val rot: Int
) {
    /** 보이는 방향 기준 크기(화소) */
    val width: Int = if (rot == 90 || rot == 270) rawH else rawW
    val height: Int = if (rot == 90 || rot == 270) rawW else rawH

    private val lock = Any()
    @Volatile private var closed = false
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    companion object {
        fun open(f: File): ImageSource {
            val rot = try {
                when (ExifInterface(f.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } catch (e: Exception) {
                0
            }
            val ext = f.extension.lowercase()
            if (ext != "gif" && ext != "bmp") {
                try {
                    val d = if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(f.absolutePath)
                    else @Suppress("DEPRECATION") BitmapRegionDecoder.newInstance(f.absolutePath, false)
                    if (d != null && d.width > 0 && d.height > 0) return ImageSource(d, null, d.width, d.height, rot)
                } catch (e: Exception) {
                    // 아래: 전체 읽기
                }
            }
            // 전체 읽기(작은 그림·GIF 첫 장면). 너무 크면 메모리를 위해 줄인다(긴 변 8192).
            val o = BitmapFactory.Options()
            o.inJustDecodeBounds = true
            BitmapFactory.decodeFile(f.absolutePath, o)
            var s = 1
            while (o.outWidth / s > 8192 || o.outHeight / s > 8192) s *= 2
            val o2 = BitmapFactory.Options()
            o2.inSampleSize = s
            o2.inPreferredConfig = Bitmap.Config.ARGB_8888
            val b = BitmapFactory.decodeFile(f.absolutePath, o2)
                ?: throw com.bf.allreader.doc.DocException("그림 파일을 읽을 수 없습니다. 손상되었거나 지원하지 않는 그림입니다.")
            val r = if (ext == "gif" || ext == "bmp") 0 else rot
            return ImageSource(null, b, b.width, b.height, r)
        }
    }

    fun recycle() {
        synchronized(lock) {
            closed = true
            try {
                decoder?.recycle()
            } catch (e: Exception) {
            }
            full?.recycle()
            full = null
        }
    }

    /**
     * 보이는 방향 좌표의 영역(x0,y0)-(x1,y1)을 sample 배 줄여 읽는다(보이는 방향으로 돌려서 돌려줌).
     */
    fun decodeRegion(x0: Int, y0: Int, x1: Int, y1: Int, sample: Int): Bitmap? = synchronized(lock) {
        if (closed) return null
        val ax0 = x0.coerceIn(0, width); val ax1 = x1.coerceIn(0, width)
        val ay0 = y0.coerceIn(0, height); val ay1 = y1.coerceIn(0, height)
        if (ax1 <= ax0 || ay1 <= ay0) return null
        // 보이는 방향 → 원본 방향 사각형
        val raw = when (rot) {
            90 -> Rect(ay0, rawH - ax1, ay1, rawH - ax0)
            180 -> Rect(rawW - ax1, rawH - ay1, rawW - ax0, rawH - ay0)
            270 -> Rect(rawW - ay1, ax0, rawW - ay0, ax1)
            else -> Rect(ax0, ay0, ax1, ay1)
        }
        raw.left = raw.left.coerceIn(0, rawW)
        raw.right = raw.right.coerceIn(0, rawW)
        raw.top = raw.top.coerceIn(0, rawH)
        raw.bottom = raw.bottom.coerceIn(0, rawH)
        if (raw.width() <= 0 || raw.height() <= 0) return null
        val part: Bitmap = if (decoder != null) {
            if (decoder.isRecycled) return null
            val o = BitmapFactory.Options()
            o.inSampleSize = max(1, sample)
            o.inPreferredConfig = Bitmap.Config.ARGB_8888
            decoder.decodeRegion(raw, o) ?: return null
        } else {
            val f = full ?: return null
            if (f.isRecycled) return null
            Bitmap.createBitmap(f, raw.left, raw.top, raw.width(), raw.height())
        }
        if (rot == 0) return part
        val m = Matrix()
        m.postRotate(rot.toFloat())
        val r = Bitmap.createBitmap(part, 0, 0, part.width, part.height, m, true)
        if (r !== part) part.recycle()
        return r
    }

    /**
     * dst(타일)에 그린다. s = 화면 화소 / 그림 화소, (ox, oy) = 타일 왼쪽 위의 화면 좌표(쪽 기준).
     */
    fun render(dst: Bitmap, s: Float, ox: Float, oy: Float) {
        dst.eraseColor(Color.WHITE)
        // 이 타일에 필요한 그림 영역(+ 바이큐빅용 여유 2화소)
        val gx0 = floor(ox / s).toInt() - 2
        val gy0 = floor(oy / s).toInt() - 2
        val gx1 = ceil((ox + dst.width) / s).toInt() + 2
        val gy1 = ceil((oy + dst.height) / s).toInt() + 2
        var sample = 1
        if (s < 1f) while (sample * 2 <= 1f / s) sample *= 2
        val cx0 = max(0, gx0); val cy0 = max(0, gy0)
        val part = decodeRegion(cx0, cy0, min(width, gx1), min(height, gy1), sample) ?: return
        try {
            val scale = s * sample  // 읽은 화소 1개가 화면 몇 화소인지
            if (scale <= 1.15f) {
                val c = Canvas(dst)
                val m = Matrix()
                m.setScale(scale, scale)
                m.postTranslate(cx0 * s - ox, cy0 * s - oy)
                c.drawBitmap(part, m, paint)
            } else {
                bicubic(part, dst, scale, cx0 * s - ox, cy0 * s - oy)
            }
        } finally {
            part.recycle()
        }
    }

    /** 원본 화소보다 크게 그릴 때: Catmull-Rom 바이큐빅 보간(두 번 나눠 계산) */
    private fun bicubic(src: Bitmap, dst: Bitmap, scale: Float, tx: Float, ty: Float) {
        val sw = src.width; val sh = src.height
        val dw = dst.width; val dh = dst.height
        val sp = IntArray(sw * sh)
        src.getPixels(sp, 0, sw, 0, 0, sw, sh)
        // 열마다 원본 x 위치와 가중치
        val xi = IntArray(dw); val xw = FloatArray(dw * 4)
        for (u in 0 until dw) {
            val fx = (u + 0.5f - tx) / scale - 0.5f
            val ix = floor(fx).toInt(); val t = fx - ix
            xi[u] = ix; cubicWeights(t, xw, u * 4)
        }
        val yi = IntArray(dh); val yw = FloatArray(dh * 4)
        for (v in 0 until dh) {
            val fy = (v + 0.5f - ty) / scale - 0.5f
            val iy = floor(fy).toInt(); val t = fy - iy
            yi[v] = iy; cubicWeights(t, yw, v * 4)
        }
        // 1단계: 가로 보간 → 행마다 (R,G,B) float
        val rowsUsedMin = max(0, (yi.minOrNull() ?: 0) - 1)
        val rowsUsedMax = min(sh - 1, (yi.maxOrNull() ?: 0) + 2)
        val nr = rowsUsedMax - rowsUsedMin + 1
        if (nr <= 0) return
        val hr = FloatArray(nr * dw); val hg = FloatArray(nr * dw); val hb = FloatArray(nr * dw)
        for (r in 0 until nr) {
            val base = (r + rowsUsedMin) * sw
            for (u in 0 until dw) {
                var ar = 0f; var ag = 0f; var ab = 0f
                val x0 = xi[u] - 1
                for (k in 0..3) {
                    val x = (x0 + k).coerceIn(0, sw - 1)
                    val p = sp[base + x]
                    val w = xw[u * 4 + k]
                    ar += w * ((p shr 16) and 255); ag += w * ((p shr 8) and 255); ab += w * (p and 255)
                }
                val i = r * dw + u
                hr[i] = ar; hg[i] = ag; hb[i] = ab
            }
        }
        // 2단계: 세로 보간
        val out = IntArray(dw * dh)
        for (v in 0 until dh) {
            val y0 = yi[v] - 1
            for (u in 0 until dw) {
                var ar = 0f; var ag = 0f; var ab = 0f
                for (k in 0..3) {
                    val y = (y0 + k).coerceIn(rowsUsedMin, rowsUsedMax) - rowsUsedMin
                    val w = yw[v * 4 + k]
                    val i = y * dw + u
                    ar += w * hr[i]; ag += w * hg[i]; ab += w * hb[i]
                }
                out[v * dw + u] = (0xFF shl 24) or (clamp(ar) shl 16) or (clamp(ag) shl 8) or clamp(ab)
            }
        }
        dst.setPixels(out, 0, dw, 0, 0, dw, dh)
    }

    private fun clamp(f: Float): Int = f.roundToInt().coerceIn(0, 255)

    /** Catmull-Rom(a = -0.5) 가중치 4개 */
    private fun cubicWeights(t: Float, w: FloatArray, o: Int) {
        val a = -0.5f
        fun k(x0: Float): Float {
            val x = kotlin.math.abs(x0)
            return when {
                x <= 1f -> (a + 2f) * x * x * x - (a + 3f) * x * x + 1f
                x < 2f -> a * x * x * x - 5f * a * x * x + 8f * a * x - 4f * a
                else -> 0f
            }
        }
        w[o] = k(1f + t); w[o + 1] = k(t); w[o + 2] = k(1f - t); w[o + 3] = k(2f - t)
    }
}
