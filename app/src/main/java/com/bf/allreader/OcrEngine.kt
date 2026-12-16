package com.bf.allreader

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions

/**
 * 온디바이스 OCR 엔진(ML Kit 한국어 번들형, 인터넷 사용 안 함).
 * 이미지 파일이나 글자 레이어가 없는 스캔 PDF 쪽을 비트맵으로 받아 글자를 추출한다.
 */
object OcrEngine {
    @Volatile
    private var recognizer: TextRecognizer? = null

    private fun client(): TextRecognizer {
        return recognizer ?: synchronized(this) {
            recognizer ?: TextRecognition.getClient(
                KoreanTextRecognizerOptions.Builder().build()
            ).also { recognizer = it }
        }
    }

    /**
     * bitmap 에서 글자를 인식해 콜백(메인 스레드)으로 전달한다.
     * 완료 후 전달받은 임시 bitmap 은 자동으로 recycle 한다.
     */
    fun recognize(bitmap: Bitmap, done: (String?) -> Unit) {
        if (bitmap.isRecycled) {
            done(null)
            return
        }
        val image = try {
            InputImage.fromBitmap(bitmap, 0)
        } catch (t: Throwable) {
            safeRecycle(bitmap)
            done(null)
            return
        }
        try {
            client().process(image)
                .addOnSuccessListener { visionText ->
                    val text = visionText.text
                        .lines()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .joinToString("\n")
                        .ifBlank { null }
                    safeRecycle(bitmap)
                    done(text)
                }
                .addOnFailureListener {
                    safeRecycle(bitmap)
                    done(null)
                }
        } catch (t: Throwable) {
            safeRecycle(bitmap)
            done(null)
        }
    }

    private fun safeRecycle(bmp: Bitmap) {
        try {
            if (!bmp.isRecycled) bmp.recycle()
        } catch (_: Throwable) {
        }
    }

    fun close() {
        synchronized(this) {
            try {
                recognizer?.close()
            } catch (_: Throwable) {
            }
            recognizer = null
        }
    }
}
