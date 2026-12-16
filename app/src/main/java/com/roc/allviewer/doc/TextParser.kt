package com.roc.allviewer.doc

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * 텍스트(TXT) 파일을 문단 목록으로 읽는다.
 * 글자 인코딩: BOM(UTF-8/UTF-16) → UTF-8 → 한국어 윈도(MS949/EUC-KR) 순서로 판단한다.
 */
object TextParser {
    private const val MAX_BYTES = 20L * 1024 * 1024
    private const val MAX_CHARS = 3_000_000

    fun parse(file: File): DocModel {
        if (file.length() > MAX_BYTES) throw DocException("텍스트 파일이 너무 큽니다(20 MB 초과).")
        val bytes = file.readBytes()
        var text = decode(bytes)
        var cut = false
        if (text.length > MAX_CHARS) {
            text = text.substring(0, MAX_CHARS)
            cut = true
        }
        val blocks = ArrayList<Block>()
        for (raw in text.split("\r\n", "\n", "\r")) {
            val line = raw.replace("\t", "    ").replace("\u000C", "")
            blocks.add(ParaBlock(Para.of(if (line.isEmpty()) " " else line)))
        }
        if (cut) blocks.add(ParaBlock(Para.of("… (파일이 길어 앞부분 300만 글자까지만 보여 줍니다)", bold = true)))
        return DocModel(blocks = blocks)
    }

    fun decode(b: ByteArray): String {
        if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte())
            return String(b, 3, b.size - 3, Charsets.UTF_8)
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte())
            return String(b, 2, b.size - 2, Charsets.UTF_16LE)
        if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte())
            return String(b, 2, b.size - 2, Charsets.UTF_16BE)
        strict(b, Charsets.UTF_8)?.let { return it }
        for (name in listOf("MS949", "x-windows-949", "EUC-KR")) {
            try {
                return String(b, Charset.forName(name))
            } catch (e: Exception) {
            }
        }
        return String(b, Charsets.ISO_8859_1)
    }

    private fun strict(b: ByteArray, cs: Charset): String? = try {
        cs.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(b)).toString()
    } catch (e: CharacterCodingException) {
        null
    }
}
