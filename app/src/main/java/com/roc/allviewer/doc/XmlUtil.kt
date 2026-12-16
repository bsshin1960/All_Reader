package com.roc.allviewer.doc

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/** ZIP 묶음 문서(docx·xlsx·pptx·hwpx) 읽기 도우미. */
class ZipDoc(file: File) {
    private val entries = HashMap<String, ByteArray>()

    init {
        ZipFile(file).use { zf ->
            var total = 0L
            val en = zf.entries()
            while (en.hasMoreElements()) {
                val e = en.nextElement()
                if (e.isDirectory) continue
                val bytes = zf.getInputStream(e).use { it.readBytes() }
                total += bytes.size
                if (total > 400L * 1024 * 1024) throw DocException("파일이 너무 큽니다.")
                entries[e.name.trimStart('/')] = bytes
            }
        }
    }

    val names: Set<String> get() = entries.keys
    fun bytes(name: String): ByteArray? = entries[name.trimStart('/')]
    fun xml(name: String): Element? = bytes(name)?.let { Xml.parse(it) }

    /** 관계 파일(_rels)을 읽어 id → 대상 경로 표를 만든다. */
    fun rels(partPath: String): Map<String, String> {
        val dir = partPath.substringBeforeLast('/', "")
        val file = partPath.substringAfterLast('/')
        val relPath = (if (dir.isEmpty()) "" else "$dir/") + "_rels/$file.rels"
        val root = xml(relPath) ?: return emptyMap()
        val map = HashMap<String, String>()
        for (r in Xml.all(root, "Relationship")) {
            val id = r.getAttribute("Id")
            val target = r.getAttribute("Target")
            if (r.getAttribute("TargetMode") == "External") continue
            map[id] = resolve(dir, target)
        }
        return map
    }

    companion object {
        fun resolve(baseDir: String, target: String): String {
            if (target.startsWith("/")) return target.trimStart('/')
            val parts = ArrayList<String>()
            if (baseDir.isNotEmpty()) parts.addAll(baseDir.split('/'))
            for (seg in target.split('/')) {
                when (seg) {
                    "", "." -> {}
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                    else -> parts.add(seg)
                }
            }
            return parts.joinToString("/")
        }
    }
}

/** 접두어(w:, a:, hp: 등)를 무시하고 요소 이름으로 찾는 간단한 XML 도우미. */
object Xml {
    fun parse(bytes: ByteArray): Element {
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = false
        try {
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        } catch (e: Exception) {
        }
        try {
            f.isExpandEntityReferences = false
        } catch (e: Exception) {
        }
        return f.newDocumentBuilder().parse(ByteArrayInputStream(bytes)).documentElement
    }

    fun local(n: Node): String = n.nodeName.substringAfter(':')

    fun kids(e: Element): List<Element> {
        val out = ArrayList<Element>()
        var c = e.firstChild
        while (c != null) {
            if (c is Element) out.add(c)
            c = c.nextSibling
        }
        return out
    }

    fun kids(e: Element, name: String): List<Element> = kids(e).filter { local(it) == name }

    fun kid(e: Element?, name: String): Element? {
        if (e == null) return null
        var c = e.firstChild
        while (c != null) {
            if (c is Element && local(c) == name) return c
            c = c.nextSibling
        }
        return null
    }

    /** 경로를 따라 내려간다. 예: path(el, "pPr", "jc") */
    fun path(e: Element?, vararg names: String): Element? {
        var cur = e
        for (n in names) cur = kid(cur, n) ?: return null
        return cur
    }

    fun all(e: Element, name: String): List<Element> {
        val out = ArrayList<Element>()
        fun walk(x: Element) {
            for (k in kids(x)) {
                if (local(k) == name) out.add(k)
                walk(k)
            }
        }
        walk(e)
        return out
    }

    fun first(e: Element?, name: String): Element? {
        if (e == null) return null
        for (k in kids(e)) {
            if (local(k) == name) return k
            val f = first(k, name)
            if (f != null) return f
        }
        return null
    }

    /** 접두어와 상관없이 속성 값을 읽는다. 없으면 null. */
    fun attr(e: Element?, name: String): String? {
        if (e == null) return null
        val attrs = e.attributes
        for (i in 0 until attrs.length) {
            val a = attrs.item(i)
            if (a.nodeName == name || a.nodeName.substringAfter(':') == name) return a.nodeValue
        }
        return null
    }

    /** 관계 id(r:id) 속성. 일반 id 속성과 헷갈리지 않도록 접두어가 있는 것을 먼저 찾는다. */
    fun rid(e: Element): String {
        val attrs = e.attributes
        for (i in 0 until attrs.length) {
            val a = attrs.item(i)
            if (a.nodeName.endsWith(":id")) return a.nodeValue
        }
        return ""
    }

    fun text(e: Element?): String = e?.textContent ?: ""

    fun parseColor(hex: String?): Int {
        if (hex == null || hex.length != 6) return 0
        return try {
            (0xFF000000.toInt()) or hex.toInt(16)
        } catch (e: Exception) {
            0
        }
    }
}
