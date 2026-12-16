package com.roc.allviewer.doc

import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import kotlin.math.min

/** Word 2007 이상(.docx) */
object DocxParser {
    fun parse(file: File): DocModel {
        val z = ZipDoc(file)
        val docPath = "word/document.xml"
        val root = z.xml(docPath) ?: throw DocException("Word 문서 본문을 찾을 수 없습니다.")
        val rels = z.rels(docPath)
        val headingOf = readHeadingStyles(z)
        val body = Xml.kid(root, "body") ?: throw DocException("Word 문서 본문이 비어 있습니다.")
        val out = ArrayList<Block>()
        walkBody(body, z, rels, headingOf, out)
        return DocModel(out)
    }

    private fun readHeadingStyles(z: ZipDoc): Map<String, Int> {
        val map = HashMap<String, Int>()
        val styles = z.xml("word/styles.xml") ?: return map
        for (s in Xml.kids(styles, "style")) {
            val id = Xml.attr(s, "styleId") ?: continue
            val name = (Xml.attr(Xml.kid(s, "name"), "val") ?: "").lowercase(Locale.ROOT)
            val level = when {
                name == "title" -> 1
                name.startsWith("heading ") -> name.removePrefix("heading ").trim().toIntOrNull() ?: 0
                else -> 0
            }
            if (level > 0) map[id] = if (name == "title") 1 else min3(level)
        }
        return map
    }

    private fun min3(v: Int) = if (v > 3) 3 else v

    private fun walkBody(
        parent: Element, z: ZipDoc, rels: Map<String, String>,
        headingOf: Map<String, Int>, out: MutableList<Block>
    ) {
        for (el in Xml.kids(parent)) {
            when (Xml.local(el)) {
                "p" -> paragraph(el, z, rels, headingOf, out)
                "tbl" -> out.add(table(el, z, rels, headingOf))
                "sdt" -> Xml.kid(el, "sdtContent")?.let { walkBody(it, z, rels, headingOf, out) }
            }
        }
    }

    private fun paragraph(
        p: Element, z: ZipDoc, rels: Map<String, String>,
        headingOf: Map<String, Int>, out: MutableList<Block>
    ) {
        val para = Para()
        val pPr = Xml.kid(p, "pPr")
        when (Xml.attr(Xml.kid(pPr, "jc"), "val")) {
            "center" -> para.align = Para.ALIGN_CENTER
            "right", "end" -> para.align = Para.ALIGN_RIGHT
            "both", "distribute" -> para.align = Para.ALIGN_JUSTIFY
        }
        val styleId = Xml.attr(Xml.kid(pPr, "pStyle"), "val")
        if (styleId != null) {
            para.heading = headingOf[styleId] ?: 0
            if (para.heading == 0 && styleId.lowercase(Locale.ROOT).contains("list")) para.bullet = "•"
        }
        if (Xml.kid(pPr, "numPr") != null) para.bullet = "•"
        val left = Xml.attr(Xml.kid(pPr, "ind"), "left") ?: Xml.attr(Xml.kid(pPr, "ind"), "start")
        para.indent = (left?.toFloatOrNull() ?: 0f) / 20f

        val images = ArrayList<ImageBlock>()
        var pageBreakAfter = false
        fun runs(container: Element) {
            for (r in Xml.kids(container)) {
                when (Xml.local(r)) {
                    "r" -> {
                        val rPr = Xml.kid(r, "rPr")
                        val bold = flag(Xml.kid(rPr, "b"))
                        val italic = flag(Xml.kid(rPr, "i"))
                        val under = Xml.kid(rPr, "u")?.let { Xml.attr(it, "val") != "none" } ?: false
                        val sz = Xml.attr(Xml.kid(rPr, "sz"), "val")?.toFloatOrNull()?.div(2f) ?: 0f
                        val colorHex = Xml.attr(Xml.kid(rPr, "color"), "val")
                        val color = if (colorHex == null || colorHex == "auto") 0 else Xml.parseColor(colorHex)
                        val sb = StringBuilder()
                        for (c in Xml.kids(r)) {
                            when (Xml.local(c)) {
                                "t" -> sb.append(c.textContent)
                                "tab" -> sb.append('\t')
                                "br", "cr" -> if (Xml.attr(c, "type") == "page") pageBreakAfter = true else sb.append('\n')
                                "drawing", "pict" -> image(c, z, rels)?.let { images.add(it) }
                            }
                        }
                        if (sb.isNotEmpty()) para.runs.add(Run(sb.toString(), bold, italic, under, sz, color))
                    }
                    "hyperlink", "smartTag", "ins", "fldSimple" -> runs(r)
                    "sdt" -> Xml.kid(r, "sdtContent")?.let { runs(it) }
                }
            }
        }
        runs(p)
        out.add(ParaBlock(para))
        out.addAll(images)
        if (pageBreakAfter) out.add(PageBreakBlock)
    }

    private fun flag(e: Element?): Boolean {
        if (e == null) return false
        val v = Xml.attr(e, "val") ?: return true
        return v != "0" && v != "false" && v != "off"
    }

    private fun image(e: Element, z: ZipDoc, rels: Map<String, String>): ImageBlock? {
        val blip = Xml.first(e, "blip") ?: Xml.first(e, "imagedata")
        val id = Xml.attr(blip, "embed") ?: Xml.attr(blip, "id") ?: return null
        val path = rels[id] ?: return null
        val data = z.bytes(path) ?: return null
        val ext = Xml.first(e, "extent")
        val cx = Xml.attr(ext, "cx")?.toFloatOrNull() ?: 0f
        val cy = Xml.attr(ext, "cy")?.toFloatOrNull() ?: 0f
        return ImageBlock(data, cx / 12700f, cy / 12700f)
    }

    private fun table(
        tbl: Element, z: ZipDoc, rels: Map<String, String>, headingOf: Map<String, Int>
    ): TableBlock {
        val rows = ArrayList<List<Cell>>()
        for (tr in Xml.kids(tbl, "tr")) {
            val cells = ArrayList<Cell>()
            for (tc in Xml.kids(tr, "tc")) {
                val blocks = ArrayList<Block>()
                walkBody(tc, z, rels, headingOf, blocks)
                val paras = ArrayList<Para>()
                for (b in blocks) {
                    when (b) {
                        is ParaBlock -> paras.add(b.para)
                        is TableBlock -> b.rows.forEach { r -> paras.add(Para.of(r.joinToString("  |  ") { it.text })) }
                        else -> {}
                    }
                }
                val fill = Xml.parseColor(Xml.attr(Xml.path(tc, "tcPr", "shd"), "fill"))
                val span = Xml.attr(Xml.path(tc, "tcPr", "gridSpan"), "val")?.toIntOrNull() ?: 1
                cells.add(Cell(paras, fill = fill))
                for (k in 1 until span) cells.add(Cell(emptyList()))
            }
            rows.add(cells)
        }
        return TableBlock(rows)
    }
}

/** Excel 2007 이상(.xlsx) */
object XlsxParser {
    /** 칸 모양(styles.xml 의 cellXfs 한 줄) */
    class Xf(
        val bold: Boolean = false, val italic: Boolean = false, val color: Int = 0, val size: Float = 0f,
        val fill: Int = 0, val borders: Int = 0, val borderColor: Int = 0xFF000000.toInt(),
        val numFmt: String = "General", val align: Int = -1, val wrap: Boolean = false
    )

    class Styles(val xfs: List<Xf>, val date1904: Boolean)

    fun parse(file: File): DocModel {
        val z = ZipDoc(file)
        val wbPath = "xl/workbook.xml"
        val wb = z.xml(wbPath) ?: throw DocException("Excel 통합 문서를 찾을 수 없습니다.")
        val rels = z.rels(wbPath)
        val shared = readShared(z)
        val pr = Xml.first(wb, "workbookPr")
        val styles = readStyles(z, Xml.attr(pr, "date1904") == "1" || Xml.attr(pr, "date1904") == "true")
        val blocks = ArrayList<Block>()
        val sheets = Xml.all(wb, "sheet")
        for ((idx, s) in sheets.withIndex()) {
            val name = Xml.attr(s, "name") ?: "시트${idx + 1}"
            if (Xml.attr(s, "state") == "hidden" || Xml.attr(s, "state") == "veryHidden") continue
            val rid = Xml.rid(s)
            val path = rels[rid] ?: continue
            val root = z.xml(path) ?: continue
            if (blocks.isNotEmpty()) blocks.add(PageBreakBlock)
            blocks.add(ParaBlock(Para.of("시트: $name", bold = true, heading = 2)))
            blocks.add(sheetTable(root, shared, styles))
        }
        if (blocks.isEmpty()) throw DocException("시트가 없습니다.")
        return DocModel(blocks, landscape = true)
    }

    private fun readShared(z: ZipDoc): List<String> {
        val root = z.xml("xl/sharedStrings.xml") ?: return emptyList()
        return Xml.kids(root, "si").map { si ->
            val sb = StringBuilder()
            for (t in Xml.all(si, "t")) {
                // 발음 표기(rPh) 안의 글자는 제외
                if (Xml.local(t.parentNode) == "rPh") continue
                sb.append(t.textContent)
            }
            if (sb.isEmpty()) sb.append(Xml.text(Xml.kid(si, "t")))
            sb.toString()
        }
    }

    /** 기본 테마 색(Office) — theme 번호로 지정된 색을 대략 맞춘다 */
    private val THEME = intArrayOf(
        0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFE7E6E6.toInt(), 0xFF44546A.toInt(),
        0xFF4472C4.toInt(), 0xFFED7D31.toInt(), 0xFFA5A5A5.toInt(), 0xFFFFC000.toInt(),
        0xFF5B9BD5.toInt(), 0xFF70AD47.toInt(), 0xFF0563C1.toInt(), 0xFF954F72.toInt()
    )
    private val INDEXED = intArrayOf(
        0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF,
        0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF,
        0x800000, 0x008000, 0x000080, 0x808000, 0x800080, 0x008080, 0xC0C0C0, 0x808080,
        0x9999FF, 0x993366, 0xFFFFCC, 0xCCFFFF, 0x660066, 0xFF8080, 0x0066CC, 0xCCCCFF,
        0x000080, 0xFF00FF, 0xFFFF00, 0x00FFFF, 0x800080, 0x800000, 0x008080, 0x0000FF,
        0x00CCFF, 0xCCFFFF, 0xCCFFCC, 0xFFFF99, 0x99CCFF, 0xFF99CC, 0xCC99FF, 0xFFCC99,
        0x3366FF, 0x33CCCC, 0x99CC00, 0xFFCC00, 0xFF9900, 0xFF6600, 0x666699, 0x969696,
        0x003366, 0x339966, 0x003300, 0x333300, 0x993300, 0x993366, 0x333399, 0x333333
    )

    /** <color rgb|theme|indexed tint> → ARGB(0 = 없음) */
    private fun color(e: org.w3c.dom.Element?): Int {
        if (e == null) return 0
        Xml.attr(e, "rgb")?.let { v ->
            val h = v.takeLast(6).toLongOrNull(16) ?: return 0
            return (0xFF000000L or h).toInt()
        }
        var base = 0
        Xml.attr(e, "theme")?.toIntOrNull()?.let { if (it in THEME.indices) base = THEME[it] }
        Xml.attr(e, "indexed")?.toIntOrNull()?.let {
            if (it == 64 || it == 65) return 0
            if (it in INDEXED.indices) base = INDEXED[it] or 0xFF000000.toInt()
        }
        if (base == 0) return 0
        val tint = Xml.attr(e, "tint")?.toDoubleOrNull() ?: 0.0
        if (tint == 0.0) return base
        fun ch(v: Int): Int = if (tint < 0) (v * (1 + tint)).toInt() else (v + (255 - v) * tint).toInt()
        return (0xFF shl 24) or (ch(base shr 16 and 255) shl 16) or (ch(base shr 8 and 255) shl 8) or ch(base and 255)
    }

    private val BUILTIN_FMT = mapOf(
        0 to "General", 1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00",
        9 to "0%", 10 to "0.00%", 11 to "0.00E+00", 12 to "# ?/?", 13 to "# ??/??",
        14 to "yyyy-mm-dd", 15 to "d-mmm-yy", 16 to "d-mmm", 17 to "mmm-yy",
        18 to "h:mm AM/PM", 19 to "h:mm:ss AM/PM", 20 to "h:mm", 21 to "h:mm:ss", 22 to "yyyy-mm-dd h:mm",
        37 to "#,##0 ;(#,##0)", 38 to "#,##0 ;[Red](#,##0)", 39 to "#,##0.00;(#,##0.00)", 40 to "#,##0.00;[Red](#,##0.00)",
        45 to "mm:ss", 46 to "[h]:mm:ss", 47 to "mm:ss.0", 48 to "##0.0E+0", 49 to "@",
        // 한국어판 엑셀에서 자주 나오는 날짜 서식 번호
        27 to "yyyy\"년\" m\"월\"", 28 to "m\"월\" d\"일\"", 29 to "m\"월\" d\"일\"",
        30 to "mm-dd-yy", 31 to "yyyy\"년\" m\"월\" d\"일\"", 32 to "h\"시\" mm\"분\"",
        33 to "h\"시\" mm\"분\" ss\"초\"", 34 to "yyyy-mm-dd", 35 to "yyyy-mm-dd", 36 to "yyyy-mm-dd",
        50 to "yyyy-mm-dd", 51 to "m\"월\" d\"일\"", 52 to "yyyy\"년\" m\"월\"", 53 to "m\"월\" d\"일\"",
        55 to "yyyy-mm-dd", 56 to "yyyy-mm-dd", 57 to "yyyy-mm-dd", 58 to "yyyy-mm-dd"
    )

    private fun readStyles(z: ZipDoc, date1904: Boolean): Styles {
        val root = z.xml("xl/styles.xml") ?: return Styles(emptyList(), date1904)
        val custom = HashMap<Int, String>()
        Xml.kid(root, "numFmts")?.let { nf ->
            for (f in Xml.kids(nf, "numFmt")) {
                val id = Xml.attr(f, "numFmtId")?.toIntOrNull() ?: continue
                custom[id] = Xml.attr(f, "formatCode") ?: continue
            }
        }
        class Font(val b: Boolean, val i: Boolean, val color: Int, val size: Float)
        val fonts = Xml.kid(root, "fonts")?.let { fs ->
            Xml.kids(fs, "font").map { f ->
                Font(
                    Xml.kid(f, "b")?.let { Xml.attr(it, "val") != "0" } ?: false,
                    Xml.kid(f, "i")?.let { Xml.attr(it, "val") != "0" } ?: false,
                    color(Xml.kid(f, "color")).let { if (it == 0xFF000000.toInt()) 0 else it },
                    Xml.attr(Xml.kid(f, "sz"), "val")?.toFloatOrNull() ?: 0f
                )
            }
        } ?: emptyList()
        val fills = Xml.kid(root, "fills")?.let { fs ->
            Xml.kids(fs, "fill").map { f ->
                val pf = Xml.kid(f, "patternFill")
                val type = Xml.attr(pf, "patternType")
                if (pf == null || type == null || type == "none") 0
                else color(Xml.kid(pf, "fgColor")).let { if (it == 0) color(Xml.kid(pf, "bgColor")) else it }
            }
        } ?: emptyList()
        val borders = Xml.kid(root, "borders")?.let { bs ->
            Xml.kids(bs, "border").map { b ->
                var mask = 0
                var col = 0
                for ((i, side) in listOf("left", "top", "right", "bottom").withIndex()) {
                    val e = Xml.kid(b, side) ?: continue
                    val st = Xml.attr(e, "style") ?: continue
                    if (st == "none") continue
                    mask = mask or (1 shl i)
                    if (col == 0) col = color(Xml.kid(e, "color"))
                }
                Pair(mask, if (col == 0) 0xFF000000.toInt() else col)
            }
        } ?: emptyList()
        val xfs = Xml.kid(root, "cellXfs")?.let { xs ->
            Xml.kids(xs, "xf").map { xf ->
                val font = fonts.getOrNull(Xml.attr(xf, "fontId")?.toIntOrNull() ?: 0)
                val fill = fills.getOrNull(Xml.attr(xf, "fillId")?.toIntOrNull() ?: 0) ?: 0
                val bd = borders.getOrNull(Xml.attr(xf, "borderId")?.toIntOrNull() ?: 0)
                val nid = Xml.attr(xf, "numFmtId")?.toIntOrNull() ?: 0
                val al = Xml.kid(xf, "alignment")
                val align = when (Xml.attr(al, "horizontal")) {
                    "center", "centerContinuous" -> Para.ALIGN_CENTER
                    "right" -> Para.ALIGN_RIGHT
                    "left" -> Para.ALIGN_LEFT
                    else -> -1
                }
                Xf(
                    font?.b ?: false, font?.i ?: false, font?.color ?: 0, font?.size ?: 0f,
                    fill, bd?.first ?: 0, bd?.second ?: 0xFF000000.toInt(),
                    custom[nid] ?: BUILTIN_FMT[nid] ?: "General", align, Xml.attr(al, "wrapText") == "1"
                )
            }
        } ?: emptyList()
        return Styles(xfs, date1904)
    }

    fun colIndex(ref: String): Int {
        var n = 0
        for (ch in ref) {
            if (ch in 'A'..'Z') n = n * 26 + (ch - 'A' + 1) else break
        }
        return n - 1
    }

    fun colName(i: Int): String {
        var n = i + 1
        val sb = StringBuilder()
        while (n > 0) {
            val r = (n - 1) % 26
            sb.insert(0, ('A' + r))
            n = (n - 1) / 26
        }
        return sb.toString()
    }

    fun numText(v: String): String {
        val d = v.toDoubleOrNull() ?: return v
        if (d == Math.rint(d) && Math.abs(d) < 1e15) return d.toLong().toString()
        var s = String.format(Locale.US, "%.10f", d).trimEnd('0')
        if (s.endsWith(".")) s = s.dropLast(1)
        return s
    }

    private class XCell(val text: String, val xf: Xf?, val numeric: Boolean)

    private fun sheetTable(root: Element, shared: List<String>, styles: Styles): TableBlock {
        val grid = HashMap<Long, XCell>()
        var maxR = -1
        var maxC = -1
        // 열 너비(글자 수 단위 → pt)
        val colW = HashMap<Int, Float>()
        val defW = Xml.attr(Xml.first(root, "sheetFormatPr"), "defaultColWidth")?.toFloatOrNull()
            ?: Xml.attr(Xml.first(root, "sheetFormatPr"), "baseColWidth")?.toFloatOrNull()?.plus(0.7f) ?: 8.43f
        Xml.first(root, "cols")?.let { cs ->
            for (c in Xml.kids(cs, "col")) {
                val a = (Xml.attr(c, "min")?.toIntOrNull() ?: continue) - 1
                val b = min(250, (Xml.attr(c, "max")?.toIntOrNull() ?: a + 1) - 1)
                val hidden = Xml.attr(c, "hidden") == "1"
                val w = if (hidden) 0f else (Xml.attr(c, "width")?.toFloatOrNull() ?: defW)
                for (i in a..b) colW[i] = w
            }
        }
        val data = Xml.first(root, "sheetData")
        if (data != null) {
            var rowAuto = 0
            for (row in Xml.kids(data, "row")) {
                val r = (Xml.attr(row, "r")?.toIntOrNull() ?: (rowAuto + 1)) - 1
                rowAuto = r + 1
                if (r > 5000) break
                var colAuto = 0
                for (c in Xml.kids(row, "c")) {
                    val ref = Xml.attr(c, "r")
                    val col = if (ref != null) colIndex(ref) else colAuto
                    colAuto = col + 1
                    if (col > 200) continue
                    val type = Xml.attr(c, "t")
                    val v = Xml.kid(c, "v")?.textContent
                    val xf = styles.xfs.getOrNull(Xml.attr(c, "s")?.toIntOrNull() ?: 0)
                    var numeric = false
                    val text = when (type) {
                        "s" -> v?.toIntOrNull()?.let { shared.getOrNull(it) } ?: ""
                        "inlineStr" -> Xml.all(c, "t").joinToString("") { it.textContent }
                        "str" -> v ?: ""
                        "b" -> if (v == "1") "TRUE" else "FALSE"
                        "e" -> v ?: "#ERR"
                        else -> if (v == null) "" else {
                            numeric = true
                            NumFormat.format(v, xf?.numFmt ?: "General", styles.date1904)
                        }
                    }
                    // 글은 없어도 색·테두리가 있는 칸은 남긴다
                    if (text.isEmpty() && (xf == null || (xf.fill == 0 && xf.borders == 0))) continue
                    grid[(r.toLong() shl 16) or col.toLong()] = XCell(text, xf, numeric)
                    if (r > maxR) maxR = r
                    if (col > maxC) maxC = col
                }
            }
        }
        return buildStyledGrid(grid, maxR, maxC, colW, defW)
    }

    private fun buildStyledGrid(grid: Map<Long, XCell>, maxR: Int, maxC: Int, colW: Map<Int, Float>, defW: Float): TableBlock {
        val head = 0xFFEEF2F7.toInt()
        val rows = ArrayList<List<Cell>>()
        if (maxR < 0 || maxC < 0) {
            rows.add(listOf(Cell.of("(빈 시트)")))
            return TableBlock(rows)
        }
        val cutR = maxR >= 2000
        val cutC = maxC >= 60
        val lastR = if (cutR) 1999 else maxR
        val lastC = if (cutC) 59 else maxC
        // 엑셀 너비 1 ≈ 글자 하나(약 5.25pt) + 여백
        val widths = FloatArray(lastC + 2)
        widths[0] = 10f + 5.5f * (lastR + 1).toString().length
        for (c in 0..lastC) {
            val w = colW[c] ?: defW
            widths[c + 1] = if (w <= 0f) 3f else w * 5.25f + 4f
        }
        val header = ArrayList<Cell>()
        header.add(Cell.of("", fill = head))
        for (c in 0..lastC) header.add(Cell(listOf(Para.of(colName(c), bold = true)), true, head, align = Para.ALIGN_CENTER))
        rows.add(header)
        for (r in 0..lastR) {
            val line = ArrayList<Cell>()
            line.add(Cell(listOf(Para.of((r + 1).toString(), bold = true)), true, head, align = Para.ALIGN_CENTER))
            for (c in 0..lastC) {
                val v = grid[(r.toLong() shl 16) or c.toLong()]
                if (v == null) {
                    line.add(Cell(emptyList()))
                    continue
                }
                val xf = v.xf
                val p = Para()
                if (v.text.isNotEmpty()) p.runs.add(
                    Run(
                        v.text, bold = xf?.bold ?: false, italic = xf?.italic ?: false,
                        size = if (xf != null && xf.size > 0f && xf.size != 11f) xf.size * 0.9f else 0f,
                        color = xf?.color ?: 0
                    )
                )
                val align = when {
                    xf != null && xf.align >= 0 -> xf.align
                    v.numeric -> Para.ALIGN_RIGHT
                    else -> Para.ALIGN_LEFT
                }
                line.add(
                    Cell(
                        listOf(p), xf?.bold ?: false, xf?.fill ?: 0, v.numeric, align,
                        xf?.borders ?: 0, xf?.borderColor ?: 0xFF000000.toInt(),
                        noWrap = !(xf?.wrap ?: false)
                    )
                )
            }
            rows.add(line)
        }
        if (cutR || cutC) {
            val note = ArrayList<Cell>()
            note.add(Cell.of("…", fill = head))
            note.add(Cell(listOf(Para.of("큰 시트라 ${lastR + 1}행 × ${lastC + 1}열까지만 보여 줍니다.")), noWrap = true))
            rows.add(note)
        }
        return TableBlock(rows, grid = true, colWidths = widths, lightGrid = true, headRows = 1)
    }

    /** 엑셀처럼 맨 위 A·B·C 줄과 왼쪽 1·2·3 칸을 붙인 표를 만든다. */
    fun buildGrid(grid: Map<Long, Pair<String, Boolean>>, maxR: Int, maxC: Int): TableBlock {
        val head = 0xFFEEF2F7.toInt()
        val rows = ArrayList<List<Cell>>()
        if (maxR < 0 || maxC < 0) {
            rows.add(listOf(Cell.of("(빈 시트)")))
            return TableBlock(rows)
        }
        val cutR = maxR >= 2000
        val cutC = maxC >= 60
        val lastR = if (cutR) 1999 else maxR
        val lastC = if (cutC) 59 else maxC
        val header = ArrayList<Cell>()
        header.add(Cell.of("", fill = head))
        for (c in 0..lastC) header.add(Cell.of(colName(c), bold = true, fill = head))
        rows.add(header)
        for (r in 0..lastR) {
            val line = ArrayList<Cell>()
            line.add(Cell.of((r + 1).toString(), bold = true, fill = head))
            for (c in 0..lastC) {
                val v = grid[(r.toLong() shl 16) or c.toLong()]
                val text = v?.first ?: ""
                val numeric = text.isNotEmpty() && text.toDoubleOrNull() != null
                line.add(Cell.of(text, bold = v?.second ?: false, alignRight = numeric))
            }
            rows.add(line)
        }
        if (cutR || cutC) {
            val note = ArrayList<Cell>()
            note.add(Cell.of("…", fill = head))
            note.add(Cell.of("큰 시트라 ${lastR + 1}행 × ${lastC + 1}열까지만 보여 줍니다."))
            rows.add(note)
        }
        return TableBlock(rows)
    }
}

/** PowerPoint 2007 이상(.pptx) */
object PptxParser {
    private const val EMU = 12700f

    fun parse(file: File): DocModel {
        val z = ZipDoc(file)
        val presPath = "ppt/presentation.xml"
        val pres = z.xml(presPath) ?: throw DocException("PowerPoint 발표 문서를 찾을 수 없습니다.")
        val rels = z.rels(presPath)
        val sz = Xml.kid(pres, "sldSz")
        val sw = (Xml.attr(sz, "cx")?.toFloatOrNull() ?: 9144000f) / EMU
        val sh = (Xml.attr(sz, "cy")?.toFloatOrNull() ?: 6858000f) / EMU
        val ids = Xml.kid(pres, "sldIdLst")?.let { Xml.kids(it, "sldId") } ?: emptyList()
        var paths = ids.mapNotNull { rels[Xml.rid(it)] }
        if (paths.isEmpty()) {
            paths = z.names.filter { it.matches(Regex("ppt/slides/slide\\d+\\.xml")) }
                .sortedBy { it.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }
        }
        val slides = ArrayList<Slide>()
        for (p in paths) {
            val root = z.xml(p) ?: continue
            val srels = z.rels(p)
            val shapes = ArrayList<Shape>()
            val tree = Xml.first(root, "spTree") ?: continue
            collect(tree, z, srels, sw, sh, shapes, intArrayOf(0))
            slides.add(Slide(shapes))
        }
        if (slides.isEmpty()) throw DocException("슬라이드가 없습니다.")
        return DocModel(slides = slides, slideW = sw, slideH = sh)
    }

    private fun xfrm(e: Element): FloatArray? {
        val x = Xml.first(e, "xfrm") ?: return null
        val off = Xml.kid(x, "off") ?: return null
        val ext = Xml.kid(x, "ext") ?: return null
        return floatArrayOf(
            (Xml.attr(off, "x")?.toFloatOrNull() ?: 0f) / EMU,
            (Xml.attr(off, "y")?.toFloatOrNull() ?: 0f) / EMU,
            (Xml.attr(ext, "cx")?.toFloatOrNull() ?: 0f) / EMU,
            (Xml.attr(ext, "cy")?.toFloatOrNull() ?: 0f) / EMU
        )
    }

    private fun collect(
        tree: Element, z: ZipDoc, rels: Map<String, String>, sw: Float, sh: Float,
        out: MutableList<Shape>, bodyCount: IntArray
    ) {
        for (el in Xml.kids(tree)) {
            when (Xml.local(el)) {
                "sp" -> {
                    val ph = Xml.first(Xml.kid(el, "nvSpPr"), "ph")
                    val phType = Xml.attr(ph, "type")
                    val isTitle = phType == "title" || phType == "ctrTitle"
                    val box = xfrm(Xml.kid(el, "spPr") ?: el) ?: if (ph != null) {
                        if (isTitle) floatArrayOf(sw * 0.06f, sh * 0.05f, sw * 0.88f, sh * 0.18f)
                        else {
                            val k = bodyCount[0]++
                            floatArrayOf(sw * 0.06f, sh * (0.27f + 0.02f * k), sw * 0.88f, sh * 0.64f)
                        }
                    } else null
                    if (box == null) continue
                    val txBody = Xml.kid(el, "txBody")
                    val defSize = if (isTitle) (if (phType == "ctrTitle") 40f else 32f) else 18f
                    val paras = if (txBody != null) textBody(txBody, defSize, isTitle) else emptyList()
                    val fillHex = Xml.attr(Xml.path(el, "spPr", "solidFill", "srgbClr"), "val")
                    val lineHex = Xml.attr(Xml.path(el, "spPr", "ln", "solidFill", "srgbClr"), "val")
                    if (paras.isEmpty() && fillHex == null && lineHex == null) continue
                    out.add(Shape(box[0], box[1], box[2], box[3], paras, Xml.parseColor(fillHex), null, Xml.parseColor(lineHex)))
                }
                "pic" -> {
                    val box = xfrm(Xml.kid(el, "spPr") ?: el) ?: continue
                    val blip = Xml.first(el, "blip")
                    val id = Xml.attr(blip, "embed") ?: continue
                    val data = rels[id]?.let { z.bytes(it) } ?: continue
                    out.add(Shape(box[0], box[1], box[2], box[3], image = data))
                }
                "grpSp" -> collect(el, z, rels, sw, sh, out, bodyCount)
                "graphicFrame" -> {
                    val box = xfrm(el) ?: continue
                    val tbl = Xml.first(el, "tbl") ?: continue
                    val paras = ArrayList<Para>()
                    for (tr in Xml.kids(tbl, "tr")) {
                        val cells = Xml.kids(tr, "tc").map { tc ->
                            Xml.all(tc, "t").joinToString("") { it.textContent }
                        }
                        paras.add(Para.of(cells.joinToString("   |   "), size = 14f))
                    }
                    out.add(Shape(box[0], box[1], box[2], box[3], paras, border = 0xFFC9D3E2.toInt()))
                }
            }
        }
    }

    private fun textBody(txBody: Element, defSize: Float, title: Boolean): List<Para> {
        val out = ArrayList<Para>()
        for (p in Xml.kids(txBody, "p")) {
            val para = Para()
            when (Xml.attr(Xml.kid(p, "pPr"), "algn")) {
                "ctr" -> para.align = Para.ALIGN_CENTER
                "r" -> para.align = Para.ALIGN_RIGHT
                "just" -> para.align = Para.ALIGN_JUSTIFY
            }
            if (!title && Xml.path(p, "pPr", "buNone") == null && Xml.path(p, "pPr", "buChar") != null) para.bullet = "•"
            for (r in Xml.kids(p)) {
                val name = Xml.local(r)
                if (name != "r" && name != "fld" && name != "br") continue
                if (name == "br") {
                    para.runs.add(Run("\n"))
                    continue
                }
                val rPr = Xml.kid(r, "rPr")
                val size = Xml.attr(rPr, "sz")?.toFloatOrNull()?.div(100f) ?: defSize
                val bold = Xml.attr(rPr, "b") == "1" || title
                val italic = Xml.attr(rPr, "i") == "1"
                val under = (Xml.attr(rPr, "u") ?: "none") != "none"
                val color = Xml.parseColor(Xml.attr(Xml.path(rPr, "solidFill", "srgbClr"), "val"))
                val t = Xml.text(Xml.kid(r, "t"))
                if (t.isNotEmpty()) para.runs.add(Run(t, bold, italic, under, size, color))
            }
            if (para.runs.isEmpty()) para.runs.add(Run(" ", size = defSize))
            out.add(para)
        }
        return out
    }
}
