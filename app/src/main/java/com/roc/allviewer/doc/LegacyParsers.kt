package com.roc.allviewer.doc

import java.io.File
import java.nio.charset.Charset

/** Word 97~2003(.doc): 본문 글과 표를 읽는다. */
object DocParser {
    fun parse(file: File): DocModel {
        val cfb = Cfb.open(file)
        val wd = cfb.stream("WordDocument") ?: throw DocException("Word 97~2003 문서가 아닙니다.")
        if (Cfb.le16(wd, 0) != 0xA5EC) throw DocException("Word 문서 머리 정보가 올바르지 않습니다.")
        val flags = Cfb.le16(wd, 0x0A)
        if (flags and 0x0100 != 0) throw DocException("암호가 걸린 Word 문서는 열 수 없습니다.")
        val tableName = if (flags and 0x0200 != 0) "1Table" else "0Table"
        val table = cfb.stream(tableName) ?: throw DocException("Word 문서의 표 정보(Table)가 없습니다.")

        val csw = Cfb.le16(wd, 32)
        val lwPos = 32 + 2 + csw * 2 + 2
        val ccpText = Cfb.le32(wd, lwPos + 3 * 4)
        val cslw = Cfb.le16(wd, 32 + 2 + csw * 2)
        val fcPos = 32 + 2 + csw * 2 + 2 + cslw * 4 + 2
        val fcClx = Cfb.le32(wd, fcPos + 33 * 8)
        val lcbClx = Cfb.le32(wd, fcPos + 33 * 8 + 4)
        val text = readText(wd, table, fcClx, lcbClx, ccpText)
        return DocModel(buildBlocks(text))
    }

    private fun readText(wd: ByteArray, table: ByteArray, fcClx: Int, lcbClx: Int, ccpText: Int): String {
        var pos = fcClx
        val end = (fcClx + lcbClx).coerceAtMost(table.size)
        while (pos < end && table[pos].toInt() == 0x01) {
            val cb = Cfb.le16(table, pos + 1)
            pos += 3 + cb
        }
        if (pos >= end || table[pos].toInt() != 0x02) throw DocException("Word 문서 글 위치 정보를 읽을 수 없습니다.")
        val lcb = Cfb.le32(table, pos + 1)
        val plc = pos + 5
        val n = (lcb - 4) / 12
        val sb = StringBuilder()
        val cp1252 = Charset.forName("windows-1252")
        for (i in 0 until n) {
            val cpStart = Cfb.le32(table, plc + i * 4)
            val cpEnd = Cfb.le32(table, plc + (i + 1) * 4)
            if (cpStart >= ccpText) break
            val len = (minOf(cpEnd, ccpText) - cpStart).coerceAtLeast(0)
            val pcd = plc + (n + 1) * 4 + i * 8
            val fcRaw = Cfb.le32(table, pcd + 2)
            val compressed = fcRaw and 0x40000000 != 0
            val fc = fcRaw and 0x3FFFFFFF
            if (compressed) {
                val off = fc / 2
                if (off + len <= wd.size) sb.append(String(wd, off, len, cp1252))
            } else {
                if (fc + len * 2 <= wd.size) sb.append(String(wd, fc, len * 2, Charsets.UTF_16LE))
            }
        }
        return sb.toString()
    }

    /** 특수 문자(문단 끝 \r, 칸 끝 \u0007, 필드 코드)를 문단·표로 정리한다. */
    fun buildBlocks(raw: String): List<Block> {
        // 필드 코드 지우기: \u0013 코드 \u0014 결과 \u0015 → 결과만 남김
        val clean = StringBuilder()
        var depth = 0
        val inCode = ArrayList<Boolean>()
        for (ch in raw) {
            when (ch) {
                '\u0013' -> { depth++; inCode.add(true) }
                '\u0014' -> if (inCode.isNotEmpty()) inCode[inCode.size - 1] = false
                '\u0015' -> if (inCode.isNotEmpty()) { inCode.removeAt(inCode.size - 1); depth-- }
                else -> if (inCode.none { it }) clean.append(ch)
            }
        }
        val out = ArrayList<Block>()
        val buf = StringBuilder()
        val pending = ArrayList<String>()
        var cells = ArrayList<Cell>()
        var rows = ArrayList<List<Cell>>()

        fun para(s: String) {
            val t = s.replace('\u000B', '\n').replace("\u0001", "").replace("\u0008", "")
            out.add(ParaBlock(Para.of(t)))
        }
        fun flushTable() {
            if (cells.isNotEmpty()) { rows.add(cells); cells = ArrayList() }
            if (rows.isNotEmpty()) { out.add(TableBlock(rows)); rows = ArrayList() }
        }
        for (ch in clean) {
            when (ch) {
                '\r' -> {
                    if (cells.isNotEmpty()) {
                        pending.add(buf.toString())
                    } else {
                        if (rows.isNotEmpty()) flushTable()
                        para(buf.toString())
                    }
                    buf.setLength(0)
                }
                '\u0007' -> {
                    if (buf.isEmpty() && pending.isEmpty() && cells.isNotEmpty()) {
                        rows.add(cells)
                        cells = ArrayList()
                    } else {
                        val all = (pending + buf.toString()).joinToString("\n").replace('\u000B', '\n')
                        cells.add(Cell.of(all))
                        pending.clear()
                        buf.setLength(0)
                    }
                }
                '\u000C' -> {
                    flushTable()
                    if (buf.isNotEmpty()) para(buf.toString())
                    buf.setLength(0)
                    out.add(PageBreakBlock)
                }
                else -> buf.append(ch)
            }
        }
        flushTable()
        if (buf.isNotEmpty()) para(buf.toString())
        return out
    }
}

/** Excel 97~2003(.xls, BIFF8): 시트의 값을 읽는다. */
object XlsParser {
    private class Rec(val type: Int, val data: ByteArray, val offset: Int)

    fun parse(file: File): DocModel {
        val cfb = Cfb.open(file)
        val wb = cfb.stream("Workbook") ?: cfb.stream("Book")?.let {
            throw DocException("Excel 5.0/95 이전 형식은 아직 열 수 없습니다.")
        } ?: throw DocException("Excel 97~2003 문서가 아닙니다.")
        val recs = records(wb)
        if (recs.any { it.type == 0x002F }) throw DocException("암호가 걸린 Excel 문서는 열 수 없습니다.")

        val sheets = ArrayList<Pair<String, Int>>()
        var sst: List<String> = emptyList()
        var i = 0
        while (i < recs.size) {
            val r = recs[i]
            when (r.type) {
                0x0085 -> {
                    val pos = Cfb.le32(r.data, 0)
                    val type = r.data[5].toInt() and 0xFF
                    val cch = r.data[6].toInt() and 0xFF
                    val name = readChars(r.data, 7, cch, true).first
                    if (type == 0) sheets.add(Pair(name, pos))
                }
                0x00FC -> {
                    val parts = ArrayList<ByteArray>()
                    parts.add(r.data)
                    var j = i + 1
                    while (j < recs.size && recs[j].type == 0x003C) { parts.add(recs[j].data); j++ }
                    sst = readSst(parts)
                }
            }
            i++
        }
        val blocks = ArrayList<Block>()
        for ((idx, sh) in sheets.withIndex()) {
            val start = recs.indexOfFirst { it.offset == sh.second }
            if (start < 0) continue
            val grid = HashMap<Long, Pair<String, Boolean>>()
            var maxR = -1
            var maxC = -1
            fun put(row: Int, col: Int, v: String) {
                if (v.isEmpty() || row > 5000 || col > 200) return
                grid[(row.toLong() shl 16) or col.toLong()] = Pair(v, false)
                if (row > maxR) maxR = row
                if (col > maxC) maxC = col
            }
            var k = start + 1
            var lastFormula: IntArray? = null
            while (k < recs.size && recs[k].type != 0x000A) {
                val d = recs[k].data
                when (recs[k].type) {
                    0x00FD -> put(Cfb.le16(d, 0), Cfb.le16(d, 2), sst.getOrNull(Cfb.le32(d, 6)) ?: "")
                    0x0203 -> put(Cfb.le16(d, 0), Cfb.le16(d, 2), XlsxParser.numText(java.lang.Double.longBitsToDouble(le64(d, 6)).toString()))
                    0x027E -> put(Cfb.le16(d, 0), Cfb.le16(d, 2), rk(Cfb.le32(d, 6)))
                    0x00BD -> {
                        val row = Cfb.le16(d, 0)
                        val first = Cfb.le16(d, 2)
                        val count = (d.size - 6) / 6
                        for (c in 0 until count) put(row, first + c, rk(Cfb.le32(d, 4 + c * 6 + 2)))
                    }
                    0x0204 -> {
                        val cch = Cfb.le16(d, 6)
                        put(Cfb.le16(d, 0), Cfb.le16(d, 2), readChars(d, 8, cch, true).first)
                    }
                    0x0006 -> {
                        val row = Cfb.le16(d, 0)
                        val col = Cfb.le16(d, 2)
                        val special = (d[12].toInt() and 0xFF) == 0xFF && (d[13].toInt() and 0xFF) == 0xFF
                        if (!special) {
                            put(row, col, XlsxParser.numText(java.lang.Double.longBitsToDouble(le64(d, 6)).toString()))
                            lastFormula = null
                        } else {
                            when (d[6].toInt()) {
                                0 -> lastFormula = intArrayOf(row, col)
                                1 -> put(row, col, if (d[8].toInt() != 0) "TRUE" else "FALSE")
                                2 -> put(row, col, "#ERR")
                            }
                        }
                    }
                    0x0207 -> {
                        val f = lastFormula
                        if (f != null && d.size >= 3) {
                            put(f[0], f[1], readChars(d, 3, Cfb.le16(d, 0), true).first)
                        }
                        lastFormula = null
                    }
                    0x0205 -> {
                        val v = d[6].toInt() and 0xFF
                        put(Cfb.le16(d, 0), Cfb.le16(d, 2), if (d[7].toInt() == 0) (if (v != 0) "TRUE" else "FALSE") else "#ERR")
                    }
                }
                k++
            }
            if (idx > 0) blocks.add(PageBreakBlock)
            blocks.add(ParaBlock(Para.of("시트: ${sh.first}", bold = true, heading = 2)))
            blocks.add(XlsxParser.buildGrid(grid, maxR, maxC))
        }
        if (blocks.isEmpty()) throw DocException("시트가 없습니다.")
        return DocModel(blocks, landscape = true)
    }

    private fun records(b: ByteArray): List<Rec> {
        val out = ArrayList<Rec>()
        var p = 0
        while (p + 4 <= b.size) {
            val type = Cfb.le16(b, p)
            val len = Cfb.le16(b, p + 2)
            if (p + 4 + len > b.size) break
            out.add(Rec(type, b.copyOfRange(p + 4, p + 4 + len), p))
            p += 4 + len
        }
        return out
    }

    private fun le64(b: ByteArray, o: Int): Long =
        (Cfb.le32(b, o).toLong() and 0xFFFFFFFFL) or (Cfb.le32(b, o + 4).toLong() shl 32)

    private fun rk(v: Int): String {
        val d: Double = if (v and 2 != 0) (v shr 2).toDouble()
        else java.lang.Double.longBitsToDouble((v and -4).toLong() shl 32)
        val r = if (v and 1 != 0) d / 100.0 else d
        return XlsxParser.numText(r.toString())
    }

    /** 글자 수 cch 만큼 읽는다(앞에 옵션 1바이트). 반환: 문자열, 다음 위치 */
    private fun readChars(b: ByteArray, at: Int, cch: Int, hasFlag: Boolean): Pair<String, Int> {
        var p = at
        var high = false
        if (hasFlag) {
            high = (b[p].toInt() and 1) != 0
            p++
        }
        return if (high) {
            val n = minOf(cch * 2, b.size - p).coerceAtLeast(0)
            Pair(String(b, p, n, Charsets.UTF_16LE), p + n)
        } else {
            val n = minOf(cch, b.size - p).coerceAtLeast(0)
            Pair(String(b, p, n, Charsets.ISO_8859_1), p + n)
        }
    }

    /** 공유 문자열 표(SST). CONTINUE 레코드로 나뉜 글자도 이어 읽는다. */
    private fun readSst(parts: List<ByteArray>): List<String> {
        var part = 0
        var p = 8
        val unique = Cfb.le32(parts[0], 4)
        val out = ArrayList<String>()
        fun avail(): Int = parts[part].size - p
        fun next(): Boolean {
            if (part + 1 >= parts.size) return false
            part++
            p = 0
            return true
        }
        fun u8(): Int {
            if (avail() < 1 && !next()) return 0
            return parts[part][p++].toInt() and 0xFF
        }
        fun u16(): Int = u8() or (u8() shl 8)
        fun u32(): Int = u16() or (u16() shl 16)
        fun skip(n: Int) {
            var left = n
            while (left > 0) {
                if (avail() <= 0 && !next()) return
                val k = minOf(left, avail())
                p += k
                left -= k
            }
        }
        for (s in 0 until unique) {
            if (avail() < 3 && !next()) break
            val cch = u16()
            val flags = u8()
            var high = flags and 1 != 0
            val runs = if (flags and 8 != 0) u16() else 0
            val ext = if (flags and 4 != 0) u32() else 0
            val sb = StringBuilder()
            var left = cch
            while (left > 0) {
                if (avail() <= 0) {
                    if (!next()) break
                    high = (u8() and 1) != 0
                }
                if (high) {
                    val n = minOf(left, avail() / 2)
                    if (n <= 0) { if (!next()) break; high = (u8() and 1) != 0; continue }
                    sb.append(String(parts[part], p, n * 2, Charsets.UTF_16LE))
                    p += n * 2
                    left -= n
                } else {
                    val n = minOf(left, avail())
                    sb.append(String(parts[part], p, n, Charsets.ISO_8859_1))
                    p += n
                    left -= n
                }
            }
            skip(runs * 4)
            skip(ext)
            out.add(sb.toString())
        }
        return out
    }
}

/** PowerPoint 97~2003(.ppt): 슬라이드별 글을 읽는다. */
object PptParser {
    fun parse(file: File): DocModel {
        val cfb = Cfb.open(file)
        val doc = cfb.stream("PowerPoint Document") ?: throw DocException("PowerPoint 97~2003 문서가 아닙니다.")
        val slwtSlides = ArrayList<MutableList<Pair<Int, String>>>()
        val containerSlides = ArrayList<MutableList<Pair<Int, String>>>()
        var slideW = 720f
        var slideH = 540f

        fun walk(start: Int, end: Int, ctx: Int, inSlwt: Boolean, inSlide: Boolean, slideTexts: MutableList<Pair<Int, String>>?) {
            var p = start
            var lastType = 1
            var cur = slideTexts
            while (p + 8 <= end) {
                val verInst = Cfb.le16(doc, p)
                val type = Cfb.le16(doc, p + 2)
                val len = Cfb.le32(doc, p + 4)
                val body = p + 8
                val next = body + len
                if (len < 0 || next > end) break
                val isContainer = (verInst and 0x0F) == 0x0F
                when {
                    type == 0x03F3 && inSlwt -> {
                        cur = ArrayList()
                        slwtSlides.add(cur)
                    }
                    type == 0x0F9F -> lastType = Cfb.le32(doc, body)
                    type == 0x0FA0 && cur != null -> cur.add(Pair(lastType, String(doc, body, len, Charsets.UTF_16LE)))
                    type == 0x0FA8 && cur != null -> cur.add(Pair(lastType, String(doc, body, len, Charsets.ISO_8859_1)))
                    type == 0x03E9 && len >= 8 -> {
                        slideW = Cfb.le32(doc, body) / 8f
                        slideH = Cfb.le32(doc, body + 4) / 8f
                    }
                    isContainer -> {
                        when (type) {
                            0x0FF0 -> {
                                // SlideListWithText: 슬라이드(instance 0)만 사용
                                if ((verInst shr 4) == 0) walk(body, next, type, true, false, null)
                            }
                            0x03EE -> {
                                val list = ArrayList<Pair<Int, String>>()
                                containerSlides.add(list)
                                walk(body, next, type, false, true, list)
                            }
                            0x03F0, 0x03F8, 0x0FD9 -> {} // 노트·마스터·머리글은 건너뜀
                            else -> walk(body, next, type, inSlwt, inSlide, cur)
                        }
                    }
                }
                p = next
            }
        }
        walk(0, doc.size, 0, false, false, null)
        val source = if (slwtSlides.any { s -> s.isNotEmpty() }) slwtSlides else containerSlides
        if (source.isEmpty()) throw DocException("슬라이드를 찾을 수 없습니다.")
        if (slideW < 100f || slideH < 100f) { slideW = 720f; slideH = 540f }
        val slides = ArrayList<Slide>()
        for (texts in source) {
            val shapes = ArrayList<Shape>()
            var y = slideH * 0.06f
            for ((t, s) in texts) {
                val title = t == 0 || t == 6
                val size = if (title) 30f else 18f
                val paras = s.split('\r', '\u000B').map { line ->
                    Para.of(line, bold = title, size = size).also {
                        if (t == 6) it.align = Para.ALIGN_CENTER
                        if (!title && line.isNotBlank()) it.bullet = "•"
                    }
                }
                val h = if (title) slideH * 0.16f else slideH * 0.6f
                shapes.add(Shape(slideW * 0.06f, y, slideW * 0.88f, h, paras))
                y += if (title) slideH * 0.2f else h
            }
            slides.add(Slide(shapes))
        }
        return DocModel(slides = slides, slideW = slideW, slideH = slideH)
    }
}
