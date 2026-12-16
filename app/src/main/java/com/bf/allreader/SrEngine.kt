package com.bf.allreader

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min

/**
 * 휴대폰 안 AI 초해상도(ESRGAN, 4배). 인터넷을 쓰지 않는다.
 * 모델의 실제 입력/출력 텐서 크기와 데이터 타입을 자동으로 읽어 안전하게 추론한다.
 */
class SrEngine private constructor(
    private val interpreter: Interpreter,
    private val inSize: Int,
    private val outSize: Int,
    private val scale: Int,
    private val isUint8Input: Boolean,
    private val isUint8Output: Boolean
) {
    private val pad: Int = if (inSize >= 64) 8 else 4
    private val core: Int = max(1, inSize - 2 * pad)

    private val inBuf: ByteBuffer = ByteBuffer.allocateDirect(interpreter.getInputTensor(0).numBytes())
        .order(ByteOrder.nativeOrder())
    private val outBuf: ByteBuffer = ByteBuffer.allocateDirect(interpreter.getOutputTensor(0).numBytes())
        .order(ByteOrder.nativeOrder())

    companion object {
        private const val TAG = "SrEngine"
        private const val DEFAULT_IN = 128
        private const val DEFAULT_CORE = 112

        @Volatile private var instance: SrEngine? = null

        /** 처음 쓸 때 한 번 만든다(약 0.3초). 실패하면 null. */
        fun get(c: Context): SrEngine? {
            instance?.let { return it }
            synchronized(this) {
                instance?.let { return it }
                return try {
                    val map: MappedByteBuffer = c.assets.openFd("esrgan.tflite").use { afd ->
                        FileInputStream(afd.fileDescriptor).use { fis ->
                            fis.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
                        }
                    }
                    val opt = Interpreter.Options().apply { setNumThreads(4) }
                    val interp = Interpreter(map, opt)

                    var inShape = interp.getInputTensor(0).shape()
                    val targetIn = if (inShape.size == 4 && inShape[1] > 0 && inShape[2] > 0) {
                        min(inShape[1], inShape[2])
                    } else {
                        DEFAULT_IN
                    }
                    if (inShape.size == 4 && (inShape[1] <= 0 || inShape[2] <= 0)) {
                        interp.resizeInput(0, intArrayOf(1, targetIn, targetIn, 3))
                        interp.allocateTensors()
                        inShape = interp.getInputTensor(0).shape()
                    } else {
                        interp.allocateTensors()
                    }
                    val outShape = interp.getOutputTensor(0).shape()
                    val inSz = if (inShape.size == 4 && inShape[1] > 0) inShape[1] else targetIn
                    val outSz = if (outShape.size == 4 && outShape[1] > 0) outShape[1] else inSz * 4
                    val sc = max(1, outSz / max(1, inSz))
                    val inU8 = interp.getInputTensor(0).dataType() == DataType.UINT8
                    val outU8 = interp.getOutputTensor(0).dataType() == DataType.UINT8

                    val e = SrEngine(interp, inSz, outSz, sc, inU8, outU8)
                    instance = e
                    e
                } catch (t: Throwable) {
                    Log.e(TAG, "Failed to initialize SrEngine", t)
                    null
                }
            }
        }

        /** 처리할 조각 수 */
        fun patches(w: Int, h: Int): Int {
            val core = instance?.core ?: DEFAULT_CORE
            return ((w + core - 1) / core) * ((h + core - 1) / core)
        }
    }

    /**
     * src(원본 화소 그대로의 영역)를 모델 배율(기본 4배)로 키운 그림을 돌려준다.
     * progress(i, n): 조각 진행, cancelled(): true 이면 멈추고 null.
     */
    @Synchronized
    fun upscale(src: Bitmap, progress: (Int, Int) -> Unit, cancelled: () -> Boolean): Bitmap? {
        if (src.isRecycled || src.width <= 0 || src.height <= 0) return null
        val safeSrc = if (src.config == Bitmap.Config.ARGB_8888) src else src.copy(Bitmap.Config.ARGB_8888, false)
            ?: return null
        val copied = safeSrc !== src
        try {
            val w = safeSrc.width
            val h = safeSrc.height
            val px = IntArray(w * h)
            safeSrc.getPixels(px, 0, w, 0, 0, w, h)

            val ow = w * scale
            val oh = h * scale
            val out = IntArray(ow * oh)
            val nx = (w + core - 1) / core
            val ny = (h + core - 1) / core
            val n = nx * ny
            var done = 0

            val oneOutF = if (!isUint8Output) FloatArray(outSize * outSize * 3) else null
            val oneOutB = if (isUint8Output) ByteArray(outSize * outSize * 3) else null

            for (py in 0 until ny) {
                for (pxi in 0 until nx) {
                    if (cancelled()) return null
                    val cx = pxi * core
                    val cy = py * core
                    val ix = cx - pad
                    val iy = cy - pad

                    inBuf.rewind()
                    if (isUint8Input) {
                        for (y in 0 until inSize) {
                            val sy = (iy + y).coerceIn(0, h - 1)
                            for (x in 0 until inSize) {
                                val p = px[sy * w + (ix + x).coerceIn(0, w - 1)]
                                inBuf.put(((p shr 16) and 255).toByte())
                                inBuf.put(((p shr 8) and 255).toByte())
                                inBuf.put((p and 255).toByte())
                            }
                        }
                    } else {
                        val inF = inBuf.asFloatBuffer()
                        inF.clear()
                        for (y in 0 until inSize) {
                            val sy = (iy + y).coerceIn(0, h - 1)
                            for (x in 0 until inSize) {
                                val p = px[sy * w + (ix + x).coerceIn(0, w - 1)]
                                inF.put(((p shr 16) and 255).toFloat())
                                inF.put(((p shr 8) and 255).toFloat())
                                inF.put((p and 255).toFloat())
                            }
                        }
                    }

                    inBuf.rewind()
                    outBuf.rewind()
                    interpreter.run(inBuf, outBuf)
                    outBuf.rewind()

                    val cw = min(core, w - cx)
                    val chh = min(core, h - cy)
                    if (isUint8Output && oneOutB != null) {
                        outBuf.get(oneOutB)
                        for (y in 0 until chh * scale) {
                            val oy = (pad * scale + y) * outSize
                            val dRow = (cy * scale + y) * ow + cx * scale
                            for (x in 0 until cw * scale) {
                                val o = (oy + pad * scale + x) * 3
                                val r = oneOutB[o].toInt() and 0xFF
                                val g = oneOutB[o + 1].toInt() and 0xFF
                                val b = oneOutB[o + 2].toInt() and 0xFF
                                out[dRow + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                            }
                        }
                    } else if (oneOutF != null) {
                        val outF = outBuf.asFloatBuffer()
                        outF.rewind()
                        outF.get(oneOutF)
                        for (y in 0 until chh * scale) {
                            val oy = (pad * scale + y) * outSize
                            val dRow = (cy * scale + y) * ow + cx * scale
                            for (x in 0 until cw * scale) {
                                val o = (oy + pad * scale + x) * 3
                                val r = clamp(oneOutF[o])
                                val g = clamp(oneOutF[o + 1])
                                val b = clamp(oneOutF[o + 2])
                                out[dRow + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                            }
                        }
                    }
                    done++
                    progress(done, n)
                }
            }
            val bmp = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
            bmp.setPixels(out, 0, ow, 0, 0, ow, oh)
            return bmp
        } finally {
            if (copied && !safeSrc.isRecycled) safeSrc.recycle()
        }
    }

    private fun clamp(f: Float): Int {
        val v = (f + 0.5f).toInt()
        return if (v < 0) 0 else if (v > 255) 255 else v
    }
}
