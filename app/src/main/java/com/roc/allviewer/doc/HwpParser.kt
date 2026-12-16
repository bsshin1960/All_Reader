package com.roc.allviewer.doc

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Inflater

/** 한글 5.0 이상(.hwp, 한글 2002~): 본문 글과 표를 읽는다. */
object HwpParser {
    private const val TAG_PARA_HEADER = 66
    private const val TAG_PARA_TEXT = 67
    private const val TAG_LIST_HEADER = 72
    private const val TAG_TABLE = 77

    private class Rec(val tag: Int, val level: Int, val data: ByteArray)

    private class CellCtx(val row: Int, val col: Int) {
        val paras = ArrayList<Para>()
    }

    private class TableCtx(val level: Int, val rows: Int, val cols: Int) {
        val cells = ArrayList<CellCtx>()
        fun newCell(row: Int, col: Int) { cells.add(CellCtx(row, col)) }
        fun current(): MutableList<Para> {
            if (cells.isEmpty()) newCell(-1, -1)
            return cells[cells.size - 1].paras
        }
    }

    fun parse(file: File): DocModel {
        val head = file.inputStream().use { s -> ByteArray(32).also { s.read(it) } }
        if (String(head, Charsets.ISO_8859_1).startsWith("HWP Document File V3")) {
            throw DocException("한글 97 이전(HWP 3.0) 형식은 아직 열 수 없습니다.")
        }
        val cfb = Cfb.open(file)
        val header = cfb.stream("FileHeader") ?: throw DocException("한글 문서가 아닙니다.")
        if (!String(header, 0, 17, Charsets.ISO_8859_1).startsWith("HWP Document File")) {
            throw DocException("한글 문서 머리 정보가 올바르지 않습니다.")
        }
        val props = Cfb.le32(header, 36)
        val compressed = props and 1 != 0
        if (props and 2 != 0) throw DocException("암호가 걸린 한글 문서는 열 수 없습니다.")
        if (props and 4 != 0) throw DocException("배포용(보기 전용) 한글 문서는 아직 열 수 없습니다.")

        val body = cfb.find("BodyText") ?: throw DocException("한글 문서 본문(BodyText)이 없습니다.")
        val sections = cfb.children(body).filter { it.name.startsWith("Section") }
            .sortedBy { it.name.removePrefix("Section").toIntOrNull() ?: 0 }
        val out = ArrayList<Block>()
        for ((i, s) in sections.withIndex()) {
            var bytes = cfb.read(s)
            if (compressed) bytes = inflate(bytes)
            if (i > 0) out.add(PageBreakBlock)
            section(records(bytes), out)
        }
        return DocModel(out)
    }

    private fun inflate(b: ByteArray): ByteArray {
        val inf = Inflater(true)
        inf.setInput(b)
        val out = ByteArrayOutputStream(b.size * 4)
        val buf = ByteArray(65536)
        try {
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0) {
                    if (inf.needsInput() || inf.needsDictionary()) break
                }
                out.write(buf, 0, n)
            }
        } finally {
            inf.end()
        }
        return out.toByteArray()
    }

    private fun records(b: ByteArray): List<Rec> {
        val out = ArrayList<Rec>()
        var p = 0
        while (p + 4 <= b.size) {
            val h = Cfb.le32(b, p)
            p += 4
            val tag = h and 0x3FF
            val level = (h ushr 10) and 0x3FF
            var size = (h ushr 20) and 0xFFF
            if (size == 0xFFF) {
                if (p + 4 > b.size) break
                size = Cfb.le32(b, p)
                p += 4
            }
            if (size < 0 || p + size > b.size) break
            out.add(Rec(tag, level, b.copyOfRange(p, p + size)))
            p += size
        }
        return out
    }

    /** 문단 글(PARA_TEXT)의 제어 문자를 정리한다. */
    fun paraText(d: ByteArray): String {
        val sb = StringBuilder()
        var i = 0
        val n = d.size / 2
        while (i < n) {
            val c = Cfb.le16(d, i * 2)
            if (c < 32) {
                when (c) {
                    0, 13 -> i += 1
                    10 -> { sb.append('\n'); i += 1 }
                    24, 25, 26, 27, 28, 29 -> i += 1
                    30, 31 -> { sb.append(' '); i += 1 }
                    9 -> { sb.append('\t'); i += 8 }
                    else -> i += 8
                }
            } else {
                sb.append(c.toChar())
                i++
            }
        }
        return sb.toString()
    }

    /** 칸 주소(행·열)대로 표를 만든다. 합쳐진 칸 자리는 빈 칸으로 채운다. */
    private fun buildRows(t: TableCtx): List<List<Cell>> {
        val cols = t.cols.coerceIn(1, 200)
        val addressed = t.cells.all { it.row >= 0 && it.col >= 0 }
        val out = ArrayList<List<Cell>>()
        if (addressed) {
            val nRows = maxOf(t.rows, (t.cells.maxOfOrNull { it.row } ?: -1) + 1).coerceIn(1, 5000)
            val grid = Array(nRows) { arrayOfNulls<Cell>(cols) }
            for (c in t.cells) {
                if (c.row < nRows && c.col < cols) {
                    grid[c.row][c.col] = Cell(c.paras.filter { !it.isBlank() }.ifEmpty { listOf(Para()) })
                }
            }
            for (r in grid) out.add(r.map { it ?: Cell(emptyList()) })
        } else {
            var row = ArrayList<Cell>()
            for (c in t.cells) {
                row.add(Cell(c.paras.filter { !it.isBlank() }.ifEmpty { listOf(Para()) }))
                if (row.size == cols) { out.add(row); row = ArrayList() }
            }
            if (row.isNotEmpty()) out.add(row)
        }
        return out
    }

    private fun section(recs: List<Rec>, out: MutableList<Block>) {
        val stack = ArrayList<TableCtx>()
        var cur: Para? = null

        fun closeTablesAbove(level: Int) {
            while (stack.isNotEmpty() && level < stack[stack.size - 1].level) {
                val t = stack.removeAt(stack.size - 1)
                val rows = buildRows(t)
                if (stack.isEmpty()) {
                    out.add(TableBlock(rows))
                } else {
                    val parentCell = stack[stack.size - 1].current()
                    for (r in rows) parentCell.add(Para.of(r.joinToString("  |  ") { it.text }))
                }
            }
        }

        for (r in recs) {
            when (r.tag) {
                TAG_PARA_HEADER -> {
                    closeTablesAbove(r.level)
                    val p = Para()
                    if (stack.isEmpty()) out.add(ParaBlock(p)) else stack[stack.size - 1].current().add(p)
                    cur = p
                }
                TAG_PARA_TEXT -> {
                    val t = paraText(r.data)
                    if (t.isNotEmpty()) cur?.runs?.add(Run(t))
                }
                TAG_TABLE -> {
                    val rows = if (r.data.size >= 8) Cfb.le16(r.data, 4) else 0
                    val cols = if (r.data.size >= 8) Cfb.le16(r.data, 6) else 1
                    stack.add(TableCtx(r.level, rows, cols))
                    cur = null
                }
                TAG_LIST_HEADER -> {
                    if (stack.isNotEmpty() && r.level == stack[stack.size - 1].level) {
                        val d = r.data
                        if (d.size >= 12) stack[stack.size - 1].newCell(Cfb.le16(d, 10), Cfb.le16(d, 8))
                        else stack[stack.size - 1].newCell(-1, -1)
                    }
                }
            }
        }
        closeTablesAbove(-1)
        // 연속된 빈 문단은 하나로 줄인다.
        var blank = 0
        val it = out.listIterator()
        while (it.hasNext()) {
            val b = it.next()
            if (b is ParaBlock && b.para.isBlank()) {
                blank++
                if (blank > 1) it.remove()
            } else {
                blank = 0
            }
        }
    }
}
