package com.roc.allviewer.doc

import org.w3c.dom.Element
import java.io.File

/** 한글 2014 이상 개방형 문서(.hwpx, OWPML) */
object HwpxParser {
    fun parse(file: File): DocModel {
        val z = ZipDoc(file)
        val sections = z.names.filter { it.matches(Regex("(?i)Contents/section\\d+\\.xml")) }
            .sortedBy { it.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }
        if (sections.isEmpty()) throw DocException("한글 문서 본문(section)을 찾을 수 없습니다.")
        val binMap = binaryItems(z)
        val out = ArrayList<Block>()
        for ((i, s) in sections.withIndex()) {
            val root = z.xml(s) ?: continue
            if (i > 0) out.add(PageBreakBlock)
            for (p in Xml.kids(root, "p")) paragraph(p, z, binMap, out)
        }
        return DocModel(out)
    }

    private fun binaryItems(z: ZipDoc): Map<String, String> {
        val map = HashMap<String, String>()
        val hpf = z.names.firstOrNull { it.endsWith("content.hpf", ignoreCase = true) } ?: return map
        val root = z.xml(hpf) ?: return map
        for (item in Xml.all(root, "item")) {
            val id = Xml.attr(item, "id") ?: continue
            val href = Xml.attr(item, "href") ?: continue
            map[id] = href.trimStart('/')
        }
        return map
    }

    private fun paragraph(p: Element, z: ZipDoc, bin: Map<String, String>, out: MutableList<Block>) {
        var para = Para()
        fun flush() {
            out.add(ParaBlock(para))
            para = Para()
        }
        for (run in Xml.kids(p)) {
            if (Xml.local(run) != "run") continue
            for (c in Xml.kids(run)) {
                when (Xml.local(c)) {
                    "t" -> {
                        val sb = StringBuilder()
                        var n = c.firstChild
                        while (n != null) {
                            if (n is Element) {
                                when (Xml.local(n)) {
                                    "tab" -> sb.append('\t')
                                    "lineBreak" -> sb.append('\n')
                                }
                            } else {
                                sb.append(n.nodeValue ?: "")
                            }
                            n = n.nextSibling
                        }
                        if (sb.isNotEmpty()) para.runs.add(Run(sb.toString()))
                    }
                    "tbl" -> {
                        if (!para.isBlank()) flush()
                        out.add(table(c, z, bin))
                    }
                    "pic" -> {
                        val ref = Xml.attr(Xml.first(c, "img"), "binaryItemIDRef")
                        val path = ref?.let { bin[it] }
                        val data = path?.let { z.bytes(it) }
                            ?: ref?.let { r -> z.names.firstOrNull { it.startsWith("BinData/$r") }?.let { z.bytes(it) } }
                        if (data != null) {
                            if (!para.isBlank()) flush()
                            val sz = Xml.first(c, "sz")
                            val w = (Xml.attr(sz, "width")?.toFloatOrNull() ?: 0f) / 100f
                            val h = (Xml.attr(sz, "height")?.toFloatOrNull() ?: 0f) / 100f
                            out.add(ImageBlock(data, w, h))
                        }
                    }
                    "ctrl", "secPr" -> {}
                    else -> {
                        // 글상자 등 다른 개체 안의 문단(subList)
                        for (sub in Xml.all(c, "subList")) {
                            for (sp in Xml.kids(sub, "p")) paragraph(sp, z, bin, out)
                        }
                    }
                }
            }
        }
        out.add(ParaBlock(para))
    }

    private fun table(tbl: Element, z: ZipDoc, bin: Map<String, String>): TableBlock {
        val rows = ArrayList<List<Cell>>()
        for (tr in Xml.kids(tbl, "tr")) {
            val cells = ArrayList<Cell>()
            for (tc in Xml.kids(tr, "tc")) {
                val blocks = ArrayList<Block>()
                val sub = Xml.kid(tc, "subList")
                if (sub != null) for (p in Xml.kids(sub, "p")) paragraph(p, z, bin, blocks)
                val paras = ArrayList<Para>()
                for (b in blocks) {
                    when (b) {
                        is ParaBlock -> if (!b.para.isBlank() || paras.isEmpty()) paras.add(b.para)
                        is TableBlock -> b.rows.forEach { r -> paras.add(Para.of(r.joinToString("  |  ") { it.text })) }
                        else -> {}
                    }
                }
                cells.add(Cell(paras))
                val span = Xml.attr(Xml.kid(tc, "cellSpan"), "colSpan")?.toIntOrNull() ?: 1
                for (k in 1 until span) cells.add(Cell(emptyList()))
            }
            rows.add(cells)
        }
        return TableBlock(rows)
    }
}
