package com.roc.allviewer

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.min

/**
 * 휴대폰 안 AI 초해상도(ESRGAN, 4배). 인터넷을 쓰지 않는다.
 * 모델: 128×128 RGB(0~255 실수) → 512×512. 큰 영역은 조각(겹침 8화소)으로 나눠 처리한다.
 * 모델 출처: TensorFlow Hub "esrgan-tf2"(captain-pool) 의 TFLite 변환본, Apache License 2.0.
 */
class SrEngine private constructor(private val interpreter: Interpreter) {

    companion object {
        const val IN = 128
        const val OUT = 512
        const val SCALE = 4
        private const val PAD = 8
        private const val CORE = IN - 2 * PAD   // 112

        @Volatile private var instance: SrEngine? = null

        /** 처음 쓸 때 한 번 만든다(약 0.3초). 실패하면 null. */
        fun get(c: Context): SrEngine? {
            instance?.let { return it }
            synchronized(this) {
                instance?.let { return it }
                return try {
                    val afd = c.assets.openFd("esrgan.tflite")
                    val ch = FileInputStream(afd.fileDescriptor).channel
                    val map: MappedByteBuffer = ch.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
                    val opt = Interpreter.Options()
                    opt.setNumThreads(4)
                    val e = SrEngine(Interpreter(map, opt))
                    instance = e
                    e
                } catch (t: Throwable) {
                    null
                }
            }
        }

        /** 처리할 조각 수 */
        fun patches(w: Int, h: Int): Int = ((w + CORE - 1) / CORE) * ((h + CORE - 1) / CORE)
    }

    private val inBuf: ByteBuffer = ByteBuffer.allocateDirect(IN * IN * 3 * 4).order(ByteOrder.nativeOrder())
    private val outBuf: ByteBuffer = ByteBuffer.allocateDirect(OUT * OUT * 3 * 4).order(ByteOrder.nativeOrder())

    /**
     * src(원본 화소 그대로의 영역)를 4배 키운 그림을 돌려준다.
     * progress(i, n): 조각 진행, cancelled(): true 이면 멈추고 null.
     */
    @Synchronized
    fun upscale(src: Bitmap, progress: (Int, Int) -> Unit, cancelled: () -> Boolean): Bitmap? {
        val w = src.width; val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val ow = w * SCALE; val oh = h * SCALE
        val out = IntArray(ow * oh)
        val nx = (w + CORE - 1) / CORE; val ny = (h + CORE - 1) / CORE
        val n = nx * ny
        var done = 0
        val inF = inBuf.asFloatBuffer(); val outF = outBuf.asFloatBuffer()
        val oneOut = FloatArray(OUT * OUT * 3)
        for (py in 0 until ny) for (pxi in 0 until nx) {
            if (cancelled()) return null
            val cx = pxi * CORE; val cy = py * CORE          // 이 조각이 맡은 부분의 왼쪽 위
            val ix = cx - PAD; val iy = cy - PAD             // 모델 입력 왼쪽 위(가장자리는 늘려 채움)
            inF.clear()
            for (y in 0 until IN) {
                val sy = (iy + y).coerceIn(0, h - 1)
                for (x in 0 until IN) {
                    val p = px[sy * w + (ix + x).coerceIn(0, w - 1)]
                    inF.put(((p shr 16) and 255).toFloat())
                    inF.put(((p shr 8) and 255).toFloat())
                    inF.put((p and 255).toFloat())
                }
            }
            inBuf.rewind(); outBuf.rewind()
            interpreter.run(inBuf, outBuf)
            outF.rewind(); outF.get(oneOut)
            // 가운데(겹침 제외) 부분만 결과에 붙인다
            val cw = min(CORE, w - cx); val chh = min(CORE, h - cy)
            for (y in 0 until chh * SCALE) {
                val oy = (PAD * SCALE + y) * OUT
                val dRow = (cy * SCALE + y) * ow + cx * SCALE
                for (x in 0 until cw * SCALE) {
                    val o = (oy + PAD * SCALE + x) * 3
                    val r = c(oneOut[o]); val g = c(oneOut[o + 1]); val b = c(oneOut[o + 2])
                    out[dRow + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            done++
            progress(done, n)
        }
        val bmp = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
        bmp.setPixels(out, 0, ow, 0, 0, ow, oh)
        return bmp
    }

    private fun c(f: Float): Int {
        val v = (f + 0.5f).toInt()
        return if (v < 0) 0 else if (v > 255) 255 else v
    }
}
