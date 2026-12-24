package com.bf.allreader

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import java.util.Locale

/**
 * 온디바이스 다국어 OCR 엔진 (ML Kit 번들형 100% 오프라인 · 한국어/일본어/중국어/영문).
 * 기기 언어에 맞는 최적의 번들 인식기를 자동 선택하며, 모든 모델이 라틴(영문) 인식을 함께 지원한다.
 */
object OcrEngine {
    @Volatile
    private var recognizer: TextRecognizer? = null
    @Volatile
    private var activeLang: String = ""

    private fun client(): TextRecognizer {
        val lang = Locale.getDefault().language
        val cur = recognizer
        if (cur != null && activeLang == lang) return cur
        return synchronized(this) {
            val cur2 = recognizer
            if (cur2 != null && activeLang == lang) return@synchronized cur2
            try { cur2?.close() } catch (_: Throwable) {}
            val created = when (lang) {
                "ja" -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
                "zh" -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
                else -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
            }
            recognizer = created
            activeLang = lang
            created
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
            activeLang = ""
        }
    }
}
