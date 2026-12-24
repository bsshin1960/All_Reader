package com.bf.allreader.doc

import java.io.File

/** 파일 내용(머리 바이트)과 확장자로 형식을 판단해 알맞은 파서를 부른다. */
object DocumentLoader {
    val IMAGE_EXT = setOf("jpg", "jpeg", "png", "gif", "bmp", "webp")

    fun load(file: File, ext: String): DocModel {
        if (ext.lowercase() == "txt") return TextParser.parse(file)
        val head = file.inputStream().use { s -> ByteArray(8).also { s.read(it) } }
        val isZip = head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
        val isOle = head[0] == 0xD0.toByte() && head[1] == 0xCF.toByte()
        val e = ext.lowercase()
        return when {
            e == "hwpx" && isZip -> HwpxParser.parse(file)
            e == "hwp" && isZip -> HwpxParser.parse(file)
            e == "hwp" -> HwpParser.parse(file)
            e == "odt" && isZip -> OdtParser.parse(file)
            e == "ofd" && isZip -> OfdParser.parse(file)
            e == "wps" -> WpsParser.parse(file, isZip, isOle)
            e == "jtd" -> JtdParser.parse(file, isZip, isOle)
            isZip -> when (e) {
                "docx", "doc" -> DocxParser.parse(file)
                "xlsx", "xls" -> XlsxParser.parse(file)
                "pptx", "ppt" -> PptxParser.parse(file)
                else -> throw DocException(GlobalDocError.politeUnsupported(e))
            }
            isOle -> when (e) {
                "doc", "docx" -> DocParser.parse(file)
                "xls", "xlsx" -> XlsParser.parse(file)
                "ppt", "pptx" -> PptParser.parse(file)
                else -> throw DocException(GlobalDocError.politeUnsupported(e))
            }
            String(head, Charsets.ISO_8859_1).startsWith("{\\rtf") ->
                throw DocException(GlobalDocError.politeUnsupported("RTF"))
            else -> throw DocException(GlobalDocError.politeUnsupported(e))
        }
    }
}
