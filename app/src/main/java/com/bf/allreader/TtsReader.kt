package com.bf.allreader

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * 읽어 주기: 휴대폰에 들어 있는 기본 음성(TTS)으로 쪽 글을 소리 내어 읽는다(인터넷 사용 안 함).
 * - 지금 쪽부터 문장 단위로 읽고, 쪽이 끝나면 다음 쪽 글을 받아 이어 읽는다.
 * - 잠깐 멈춤: 읽던 문장 번호를 기억했다가 그 문장부터 다시 읽는다.
 */
class TtsReader(
    context: Context,
    /** 쪽 글 가져오기(작업이 끝나면 done 호출, 글이 없으면 null) */
    private val pageText: (page: Int, done: (String?) -> Unit) -> Unit,
    private val pageCount: () -> Int,
    private val listener: Listener
) {
    interface Listener {
        /** 상태가 바뀜(읽는 중·멈춤·끝) */
        fun onTtsState(playing: Boolean, page: Int, message: String?)
        /** 다음 쪽으로 넘어감 */
        fun onTtsPage(page: Int)
        /** 음성을 쓸 수 없음 */
        fun onTtsError(message: String, installVoice: Boolean)
    }

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pendingStart: Int? = null

    var speed = 1.0f
        set(v) {
            field = v
            tts?.setSpeechRate(v)
            if (playing) restartSentence()
        }

    var playing = false
        private set
    var page = 0
        private set
    private var sentences: List<String> = emptyList()
    private var index = 0
    private var session = 0
    private var emptyRun = 0

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            main.post { onInit(status) }
        }
    }

    private fun onInit(status: Int) {
        val t = tts ?: return
        val lang = Locale.getDefault().language
        if (status != TextToSpeech.SUCCESS) {
            val msg = when (lang) {
                "ja" -> "この端末では音声読み上げ(TTS)エンジンを利用できません。設定のテキスト読み上げをご確認ください。"
                "zh" -> "当前设备无法使用语音朗读(TTS)引擎，请检查系统设置中的文字转语音选项。"
                "ko" -> "이 휴대폰에서 음성 읽기 엔진을 쓸 수 없습니다.\n설정 → 일반 → 글자 읽어주기(TTS)를 확인해 주세요."
                else -> "Text-to-Speech (TTS) engine is unavailable on this device. Please check your device TTS settings."
            }
            listener.onTtsError(msg, true)
            return
        }
        val targetLocale = when (lang) {
            "ko" -> Locale.KOREAN
            "ja" -> Locale.JAPANESE
            "zh" -> Locale.SIMPLIFIED_CHINESE
            else -> Locale.US
        }
        var r = t.setLanguage(targetLocale)
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            r = t.setLanguage(Locale.US)
        }
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            val msg = when (lang) {
                "ja" -> "音声データが見つかりません。端末の設定から音声データをインストールしてください。"
                "zh" -> "未找到语音数据，请在系统设置中下载对应的语音包。"
                "ko" -> "휴대폰에 음성 데이터가 없습니다.\n'음성 데이터 설치'를 눌러 음성을 내려받아 주세요."
                else -> "Voice data is missing on this device. Please install TTS voice data in settings."
            }
            listener.onTtsError(msg, true)
            return
        }
        t.setSpeechRate(speed)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) {
                main.post { onUtteranceDone(id) }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                main.post { onUtteranceDone(id) }
            }
        })
        ready = true
        pendingStart?.let { pendingStart = null; start(it) }
    }

    /** page 쪽 처음부터 읽기 */
    fun start(from: Int) {
        if (!ready) {
            pendingStart = from
            return
        }
        session++
        emptyRun = 0
        loadPage(from, 0)
    }

    fun pause() {
        if (!playing) return
        playing = false
        session++
        tts?.stop()
        listener.onTtsState(false, page, "멈춤")
    }

    fun resume() {
        if (playing) return
        if (sentences.isEmpty()) {
            start(page); return
        }
        session++
        playing = true
        listener.onTtsState(true, page, null)
        speakCurrent()
    }

    fun stop() {
        session++
        playing = false
        sentences = emptyList()
        index = 0
        tts?.stop()
        listener.onTtsState(false, page, null)
    }

    fun shutdown() {
        session++
        playing = false
        try {
            tts?.stop(); tts?.shutdown()
        } catch (e: Exception) {
        }
        tts = null
    }

    private fun restartSentence() {
        session++
        tts?.stop()
        speakCurrent()
    }

    private fun loadPage(p: Int, startIndex: Int) {
        val my = session
        page = p
        playing = true
        listener.onTtsState(true, p, "글을 읽어 오는 중…")
        pageText(p) { text ->
            if (my != session) return@pageText
            val list = split(text ?: "")
            if (list.isEmpty()) {
                emptyRun++
                if (emptyRun >= 3 || p + 1 >= pageCount()) {
                    playing = false
                    listener.onTtsState(
                        false, p,
                        if (p + 1 >= pageCount() && emptyRun < 3) "마지막 쪽까지 읽었습니다."
                        else "읽을 글자가 없습니다(그림·스캔 문서일 수 있습니다)."
                    )
                    return@pageText
                }
                nextPage()
                return@pageText
            }
            emptyRun = 0
            sentences = list
            index = startIndex.coerceIn(0, list.size - 1)
            listener.onTtsState(true, p, null)
            speakCurrent()
        }
    }

    private fun nextPage() {
        val n = page + 1
        if (n >= pageCount()) {
            playing = false
            sentences = emptyList()
            listener.onTtsState(false, page, "마지막 쪽까지 읽었습니다.")
            return
        }
        listener.onTtsPage(n)
        loadPage(n, 0)
    }

    private fun speakCurrent() {
        val t = tts ?: return
        if (index >= sentences.size) {
            nextPage(); return
        }
        val id = "$session:$index"
        t.speak(sentences[index], TextToSpeech.QUEUE_FLUSH, Bundle(), id)
    }

    private fun onUtteranceDone(id: String?) {
        if (!playing || id == null) return
        val parts = id.split(':')
        if (parts.size != 2 || parts[0].toIntOrNull() != session) return
        index = (parts[1].toIntOrNull() ?: index) + 1
        speakCurrent()
    }

    companion object {
        /** 문장 단위로 나눈다(너무 긴 문장은 약 300자로 자른다). */
        fun split(text: String): List<String> {
            val clean = text.replace('\u000C', ' ').replace(Regex("[ \\t]+"), " ")
                .replace(Regex("-\\n(?=[a-z])"), "")
            val out = ArrayList<String>()
            val sb = StringBuilder()
            fun flush() {
                val s = sb.toString().trim()
                if (s.any { it.isLetterOrDigit() }) out.add(s)
                sb.setLength(0)
            }
            for ((i, ch) in clean.withIndex()) {
                if (ch == '\n') {
                    // 줄 끝이 문장 끝이 아니면 이어 붙인다(PDF 는 줄마다 끊겨 있음)
                    val prev = sb.trimEnd().lastOrNull()
                    val next = clean.getOrNull(i + 1)
                    if (prev == null || prev in ".?!。:" || next == '\n' || next == '•' || next == '-') flush() else sb.append(' ')
                    continue
                }
                sb.append(ch)
                if (ch in ".?!。" && (i + 1 >= clean.length || clean[i + 1].isWhitespace())) flush()
                else if (sb.length >= 300 && ch.isWhitespace()) flush()
            }
            flush()
            return out
        }
    }
}
