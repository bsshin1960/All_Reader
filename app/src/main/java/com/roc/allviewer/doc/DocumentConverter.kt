package com.roc.allviewer.doc

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * Word·Excel·PPT·HWP 문서를 휴대폰 안에서 PDF 로 바꾼다.
 * 결과는 캐시 폴더에 저장해 두고, 같은 파일을 다시 열면 바로 쓴다.
 */
object DocumentConverter {
    /** 쪽 글자 파일에서 쪽과 쪽을 나누는 글자 */
    const val PAGE_SEP = "\u000C"

    /** 변환된 PDF 옆에 저장한 쪽별 글자 파일(없으면 null) */
    fun textFileFor(pdf: File): File? {
        val t = File(pdf.parentFile, pdf.name.removeSuffix(".pdf") + ".txt")
        return if (t.exists()) t else null
    }

    /** 변환된 PDF 옆에 저장한 목차 파일(쪽\t단계\t제목). 없으면 빈 목록 */
    fun outlineFor(pdf: File): List<Triple<Int, Int, String>> {
        val t = File(pdf.parentFile, pdf.name.removeSuffix(".pdf") + ".toc")
        if (!t.exists()) return emptyList()
        return try {
            t.readLines(Charsets.UTF_8).mapNotNull { line ->
                val p = line.split('\t', limit = 3)
                if (p.size < 3) null else Triple(p[0].toInt(), p[1].toInt(), p[2])
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun convert(context: Context, src: File, ext: String, key: String): File {
        val dir = File(context.cacheDir, "converted")
        if (!dir.exists()) dir.mkdirs()
        val base = hash("$key|${src.length()}|${src.lastModified()}|v3")
        val name = "$base.pdf"
        val out = File(dir, name)
        if (out.exists() && out.length() > 0) return out
        val tmp = File(dir, "$name.tmp")
        val e = ext.lowercase()
        if (e in DocumentLoader.IMAGE_EXT) {
            ImageRenderer.render(src, tmp)
        } else {
            val model = DocumentLoader.load(src, ext)
            val r = DocRenderer(model)
            val texts = r.render(tmp)
            File(dir, "$base.txt").writeText(texts.joinToString(PAGE_SEP), Charsets.UTF_8)
            File(dir, "$base.toc").writeText(
                r.outline.joinToString("\n") { "${it.first}\t${it.second}\t${it.third.replace('\t', ' ').replace('\n', ' ')}" },
                Charsets.UTF_8
            )
        }
        if (!tmp.renameTo(out)) {
            tmp.copyTo(out, overwrite = true)
            tmp.delete()
        }
        trim(dir)
        return out
    }

    /** 캐시가 200 MB를 넘으면 오래된 것부터 지운다. */
    private fun trim(dir: File) {
        val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total < 200L * 1024 * 1024) break
            total -= f.length()
            f.delete()
        }
    }

    private fun hash(s: String): String {
        val d = MessageDigest.getInstance("SHA-1").digest(s.toByteArray())
        return d.joinToString("") { "%02x".format(it) }
    }
}
