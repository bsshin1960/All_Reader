package com.bf.allreader.doc

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.StringReader
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.ZipFile

/**
 * 글로벌 확장 문서 오프라인 자체 파서 (v0.94):
 * - OdtParser : LibreOffice / OpenDocument (.odt, ZIP + content.xml)
 * - OfdParser : 중국 국가표준 전자문서 (.ofd, ZIP + OFD.xml / Pages/Page_N/Content.xml)
 * - WpsParser : Kingsoft WPS Writer (.wps, OOXML/ZIP 또는 OLE2)
 * - JtdParser : 일본 이치타로 Ichitaro (.jtd, OLE2 복합문서)
 *
 * 저사양 또는 암호화/특수 서식 파일에서 파싱이 불가할 경우 사용자 언어로 정중한 사과 안내를 반환한다.
 */
object GlobalDocError {
    fun politeUnsupported(ext: String): String {
        val lang = Locale.getDefault().language
        val e = ext.uppercase()
        return when (lang) {
            "ja" -> "申し訳ありません。この $e ファイルは暗号化されているか、特殊な形式のため端末上で開くことができませんでした。PDFまたはDOCX形式に変換してお試しください。"
            "zh" -> "很抱歉，此 $e 文件可能已加密或包含特殊格式，当前设备无法直接打开。建议转换为 PDF 或 DOCX 后重试。"
            "ko" -> "죄송합니다. 이 $e 파일은 암호화되었거나 특수한 서식을 포함하고 있어 현재 기기에서 열지 못했습니다. PDF 또는 DOCX로 변환해 열어 보시기 바랍니다."
            else -> "Sorry, this $e file could not be opened on this device because it may be encrypted or use an unsupported layout. Please try converting it to PDF or DOCX."
        }
    }
}

/** OpenDocument Text (.odt) 경량 오프라인 파서 */
object OdtParser {
    fun parse(file: File): DocModel {
        val blocks = ArrayList<Block>()
        ZipFile(file).use { zip ->
            val entry = zip.getEntry("content.xml")
                ?: throw DocException(GlobalDocError.politeUnsupported("ODT"))
            val xml = zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
            val xp = factory.newPullParser()
            xp.setInput(StringReader(xml))

            var inTable = false
            val tableRows = ArrayList<List<Cell>>()
            var currentRow: ArrayList<Cell>? = null
            var inCell = false
            var cellParas: ArrayList<Para>? = null
            var currentPara: Para? = null

            var ev = xp.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        val name = xp.name.substringAfter(':')
                        when (name) {
                            "h" -> {
                                val lvl = (xp.getAttributeValue(null, "text:outline-level")
                                    ?: xp.getAttributeValue(null, "outline-level"))?.toIntOrNull() ?: 1
                                currentPara = Para(heading = lvl.coerceIn(1, 3))
                            }
                            "p" -> {
                                currentPara = Para()
                            }
                            "tab" -> currentPara?.add("    ")
                            "s" -> {
                                val c = (xp.getAttributeValue(null, "text:c")
                                    ?: xp.getAttributeValue(null, "c"))?.toIntOrNull() ?: 1
                                currentPara?.add(" ".repeat(c.coerceIn(1, 16)))
                            }
                            "line-break" -> currentPara?.add("\n")
                            "table" -> {
                                inTable = true
                                tableRows.clear()
                            }
                            "table-row" -> {
                                if (inTable) currentRow = ArrayList()
                            }
                            "table-cell" -> {
                                if (inTable) {
                                    inCell = true
                                    cellParas = ArrayList()
                                }
                            }
                            "image" -> {
                                val href = xp.getAttributeValue(null, "xlink:href")
                                    ?: xp.getAttributeValue(null, "href")
                                if (!href.isNullOrBlank() && !inTable) {
                                    val imgEntry = zip.getEntry(href)
                                    if (imgEntry != null && imgEntry.size in 1..6_000_000) {
                                        val bytes = zip.getInputStream(imgEntry).use { it.readBytes() }
                                        blocks.add(ImageBlock(bytes))
                                    }
                                }
                            }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val t = xp.text
                        if (!t.isNullOrEmpty() && currentPara != null) {
                            currentPara.add(t, bold = currentPara.heading > 0)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val name = xp.name.substringAfter(':')
                        when (name) {
                            "h", "p" -> {
                                val p = currentPara
                                currentPara = null
                                if (p != null) {
                                    if (inCell) {
                                        cellParas?.add(p)
                                    } else if (!p.isBlank()) {
                                        blocks.add(ParaBlock(p))
                                    }
                                }
                            }
                            "table-cell" -> {
                                if (inCell) {
                                    val ps = cellParas?.takeIf { it.isNotEmpty() } ?: listOf(Para.of(""))
                                    currentRow?.add(Cell(ps))
                                    cellParas = null
                                    inCell = false
                                }
                            }
                            "table-row" -> {
                                val r = currentRow
                                currentRow = null
                                if (r != null && r.isNotEmpty()) tableRows.add(r)
                            }
                            "table" -> {
                                if (inTable && tableRows.isNotEmpty()) {
                                    blocks.add(TableBlock(ArrayList(tableRows), grid = true))
                                }
                                tableRows.clear()
                                inTable = false
                            }
                        }
                    }
                }
                ev = xp.next()
            }
        }
        if (blocks.isEmpty()) throw DocException(GlobalDocError.politeUnsupported("ODT"))
        return DocModel(blocks = blocks)
    }
}

/** 중국 국가표준 전자문서 OFD (.ofd, ZIP + XML) 경량 오프라인 파서 */
object OfdParser {
    fun parse(file: File): DocModel {
        val blocks = ArrayList<Block>()
        ZipFile(file).use { zip ->
            val contentEntries = zip.entries().toList()
                .filter { !it.isDirectory && it.name.endsWith("Content.xml", ignoreCase = true) }
                .sortedBy { naturalKey(it.name) }

            val xmlEntries = if (contentEntries.isNotEmpty()) {
                contentEntries
            } else {
                zip.entries().toList()
                    .filter { !it.isDirectory && it.name.endsWith(".xml", ignoreCase = true) }
                    .sortedBy { naturalKey(it.name) }
            }

            val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
            for ((idx, entry) in xmlEntries.withIndex()) {
                val xml = try {
                    zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                } catch (_: Throwable) {
                    continue
                }
                val pageLines = extractOfdLines(factory, xml)
                if (pageLines.isNotEmpty()) {
                    if (blocks.isNotEmpty() && idx > 0) blocks.add(PageBreakBlock)
                    for (line in pageLines) {
                        blocks.add(ParaBlock(Para.of(line)))
                    }
                }
            }

            // 스캔형 OFD(텍스트 없이 이미지만 포함된 경우) 이미지 추출
            if (blocks.isEmpty()) {
                val imgs = zip.entries().toList()
                    .filter {
                        !it.isDirectory && (
                            it.name.endsWith(".png", true) ||
                                it.name.endsWith(".jpg", true) ||
                                it.name.endsWith(".jpeg", true)
                            )
                    }
                    .sortedBy { naturalKey(it.name) }
                for (img in imgs.take(30)) {
                    if (img.size in 1..6_000_000) {
                        blocks.add(ImageBlock(zip.getInputStream(img).use { it.readBytes() }))
                    }
                }
            }
        }
        if (blocks.isEmpty()) throw DocException(GlobalDocError.politeUnsupported("OFD"))
        return DocModel(blocks = blocks)
    }

    private fun extractOfdLines(factory: XmlPullParserFactory, xml: String): List<String> {
        val xp = factory.newPullParser()
        xp.setInput(StringReader(xml))
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var inTextCode = false
        var lastY = -1f

        var ev = xp.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    val name = xp.name.substringAfter(':')
                    if (name.equals("TextCode", ignoreCase = true)) {
                        inTextCode = true
                        val y = xp.getAttributeValue(null, "Y")?.toFloatOrNull()
                        if (y != null && lastY >= 0f && kotlin.math.abs(y - lastY) > 2.5f && cur.isNotEmpty()) {
                            out.add(cur.toString().trim())
                            cur.clear()
                        }
                        if (y != null) lastY = y
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inTextCode) cur.append(xp.text)
                }
                XmlPullParser.END_TAG -> {
                    val name = xp.name.substringAfter(':')
                    if (name.equals("TextCode", ignoreCase = true)) {
                        inTextCode = false
                    } else if (name.equals("TextObject", ignoreCase = true) && cur.isNotEmpty()) {
                        out.add(cur.toString().trim())
                        cur.clear()
                    }
                }
            }
            ev = xp.next()
        }
        if (cur.isNotEmpty()) out.add(cur.toString().trim())
        return out.filter { it.isNotBlank() }
    }

    private fun naturalKey(s: String): String =
        Regex("\\d+").replace(s) { it.value.padStart(6, '0') }
}

/** Kingsoft WPS Writer (.wps) 경량 오프라인 파서 (ZIP/OOXML + OLE2 호환) */
object WpsParser {
    fun parse(file: File, isZip: Boolean, isOle: Boolean): DocModel {
        if (isZip) {
            try {
                return DocxParser.parse(file)
            } catch (_: Throwable) {
            }
            try {
                return OdtParser.parse(file)
            } catch (_: Throwable) {
            }
        }
        if (isOle) {
            try {
                return DocParser.parse(file)
            } catch (_: Throwable) {
            }
            val lines = extractOleReadableText(file, Charset.forName("GBK"))
            if (lines.isNotEmpty()) {
                return DocModel(blocks = lines.map { ParaBlock(Para.of(it)) })
            }
        }
        throw DocException(GlobalDocError.politeUnsupported("WPS"))
    }
}

/** 일본 이치타로 Ichitaro (.jtd) 경량 오프라인 파서 (OLE2 복합문서) */
object JtdParser {
    fun parse(file: File, isZip: Boolean, isOle: Boolean): DocModel {
        if (isOle) {
            val lines = extractOleReadableText(file, Charset.forName("MS932"))
            if (lines.isNotEmpty()) {
                return DocModel(blocks = lines.map { ParaBlock(Para.of(it)) })
            }
        } else if (isZip) {
            try {
                return OdtParser.parse(file)
            } catch (_: Throwable) {
            }
        }
        throw DocException(GlobalDocError.politeUnsupported("JTD"))
    }
}

/**
 * OLE2 복합 문서 내부 스트림에서 UTF-16LE 및 지역 문자셋(MS932/GBK) 기반의
 * 읽기 가능한 문단을 안전하게 추출한다 (JTD/구형 WPS 공용 경량 추출기).
 */
private fun extractOleReadableText(file: File, fallbackCharset: Charset): List<String> {
    val raw = file.readBytes()
    val cfb = try {
        Cfb(raw)
    } catch (_: Throwable) {
        return emptyList()
    }
    val preferred = listOf("DocumentText", "Text", "Body", "WordDocument", "WpsText", "Contents")
    val candidates = ArrayList<ByteArray>()
    for (name in preferred) {
        cfb.stream(name)?.let { if (it.size >= 8) candidates.add(it) }
    }
    if (candidates.isEmpty()) {
        for (name in cfb.listStreams()) {
            if (name.startsWith("\u0005") || name.equals("CompObj", true)) continue
            cfb.stream(name)?.let { if (it.size >= 16) candidates.add(it) }
        }
    }

    val out = ArrayList<String>()
    for (bytes in candidates) {
        val utf16Lines = scanUtf16LeLines(bytes)
        if (utf16Lines.isNotEmpty()) {
            out.addAll(utf16Lines)
            continue
        }
        val mbLines = scanMultibyteLines(bytes, fallbackCharset)
        if (mbLines.isNotEmpty()) out.addAll(mbLines)
    }
    return out.distinct().take(2000)
}

private fun scanUtf16LeLines(bytes: ByteArray): List<String> {
    val out = ArrayList<String>()
    val sb = StringBuilder()
    var i = 0
    while (i + 1 < bytes.size) {
        val ch = ((bytes[i].toInt() and 0xFF) or ((bytes[i + 1].toInt() and 0xFF) shl 8)).toChar()
        if (isReadableChar(ch)) {
            sb.append(ch)
        } else if (ch == '\r' || ch == '\n') {
            flushLine(sb, out)
        } else {
            flushLine(sb, out)
        }
        i += 2
    }
    flushLine(sb, out)
    return out
}

private fun scanMultibyteLines(bytes: ByteArray, cs: Charset): List<String> {
    val text = try {
        String(bytes, cs)
    } catch (_: Throwable) {
        return emptyList()
    }
    val out = ArrayList<String>()
    val sb = StringBuilder()
    for (ch in text) {
        if (isReadableChar(ch)) {
            sb.append(ch)
        } else {
            flushLine(sb, out)
        }
    }
    flushLine(sb, out)
    return out
}

private fun isReadableChar(ch: Char): Boolean {
    val c = ch.code
    return ch == ' ' || ch == '\t' ||
        (c in 0x20..0x7E) ||
        (c in 0x3000..0x30FF) || // 일본어 구두점·히라가나·가타카나
        (c in 0x4E00..0x9FFF) || // 한중일 통합 한자
        (c in 0xAC00..0xD7A3) || // 한글 음절
        (c in 0xFF01..0xFF60)    // 전각 기호/영숫자
}

private fun flushLine(sb: StringBuilder, out: MutableList<String>) {
    val s = sb.toString().trim()
    sb.clear()
    if (s.length >= 4 && s.any { it.code > 0x7F || it.isLetterOrDigit() }) {
        out.add(s)
    }
}
