package com.bf.allreader.doc

import java.io.File

/**
 * OLE2 복합 문서(Compound File Binary) 읽기.
 * .doc · .xls · .ppt · .hwp(5.0) 파일의 바깥 상자 형식이다.
 */
class Cfb(private val data: ByteArray) {

    class Entry(
        val name: String, val type: Int, val left: Int, val right: Int, val child: Int,
        val start: Int, val size: Long
    )

    private val sectorSize: Int
    private val miniSectorSize: Int
    private val miniCutoff: Long
    private val fat: IntArray
    private val miniFat: IntArray
    private val entries: List<Entry>
    private val miniStream: ByteArray

    init {
        if (!isCfb(data)) throw DocException("문서 형식(OLE2)이 아닙니다.")
        sectorSize = 1 shl u16(0x1E)
        miniSectorSize = 1 shl u16(0x20)
        val numFat = i32(0x2C)
        val firstDir = i32(0x30)
        miniCutoff = i32(0x38).toLong() and 0xFFFFFFFFL
        val firstMiniFat = i32(0x3C)
        val firstDifat = i32(0x44)

        // FAT 섹터 목록(DIFAT)
        val fatSectors = ArrayList<Int>()
        for (i in 0 until 109) {
            val s = i32(0x4C + i * 4)
            if (s >= 0) fatSectors.add(s)
        }
        var d = firstDifat
        var guard = 0
        val perSector = sectorSize / 4 - 1
        while (d >= 0 && guard++ < 10000) {
            val off = sectorOffset(d)
            for (i in 0 until perSector) {
                val s = i32(off + i * 4)
                if (s >= 0) fatSectors.add(s)
            }
            d = i32(off + perSector * 4)
        }
        val fatList = IntArray(fatSectors.size * (sectorSize / 4))
        var k = 0
        for (s in fatSectors) {
            val off = sectorOffset(s)
            for (i in 0 until sectorSize / 4) {
                if (k < fatList.size) fatList[k++] = if (off + i * 4 + 4 <= data.size) i32(off + i * 4) else -1
            }
        }
        fat = fatList

        val miniFatBytes = if (firstMiniFat >= 0) chain(firstMiniFat, Long.MAX_VALUE) else ByteArray(0)
        miniFat = IntArray(miniFatBytes.size / 4) { le32(miniFatBytes, it * 4) }

        val dirBytes = chain(firstDir, Long.MAX_VALUE)
        val list = ArrayList<Entry>()
        for (i in 0 until dirBytes.size / 128) {
            val o = i * 128
            val nameLen = (dirBytes[o + 0x40].toInt() and 0xFF) or ((dirBytes[o + 0x41].toInt() and 0xFF) shl 8)
            val chars = ((nameLen / 2) - 1).coerceIn(0, 31)
            val sb = StringBuilder()
            for (c in 0 until chars) {
                sb.append(((dirBytes[o + c * 2].toInt() and 0xFF) or ((dirBytes[o + c * 2 + 1].toInt() and 0xFF) shl 8)).toChar())
            }
            list.add(
                Entry(
                    sb.toString(), dirBytes[o + 0x42].toInt() and 0xFF,
                    le32(dirBytes, o + 0x44), le32(dirBytes, o + 0x48), le32(dirBytes, o + 0x4C),
                    le32(dirBytes, o + 0x74), le32(dirBytes, o + 0x78).toLong() and 0xFFFFFFFFL
                )
            )
        }
        entries = list
        val root = list.firstOrNull { it.type == 5 }
        miniStream = if (root != null && root.start >= 0) chain(root.start, root.size) else ByteArray(0)
    }

    private fun u16(o: Int): Int = (data[o].toInt() and 0xFF) or ((data[o + 1].toInt() and 0xFF) shl 8)
    private fun i32(o: Int): Int = le32(data, o)
    private fun sectorOffset(s: Int): Int = (s + 1) * sectorSize

    private fun chain(start: Int, size: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var s = start
        var guard = 0
        while (s >= 0 && s < fat.size && guard++ < 2_000_000) {
            val off = sectorOffset(s)
            if (off >= data.size) break
            val len = minOf(sectorSize, data.size - off)
            out.write(data, off, len)
            if (out.size() >= size) break
            s = fat[s]
        }
        val b = out.toByteArray()
        return if (size < b.size) b.copyOf(size.toInt()) else b
    }

    private fun miniChain(start: Int, size: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var s = start
        var guard = 0
        while (s >= 0 && s < miniFat.size && guard++ < 2_000_000) {
            val off = s * miniSectorSize
            if (off >= miniStream.size) break
            out.write(miniStream, off, minOf(miniSectorSize, miniStream.size - off))
            if (out.size() >= size) break
            s = miniFat[s]
        }
        val b = out.toByteArray()
        return if (size < b.size) b.copyOf(size.toInt()) else b
    }

    /** 보관함(storage) 안의 바로 아래 항목들 */
    fun children(storage: Entry): List<Entry> {
        val out = ArrayList<Entry>()
        fun walk(i: Int, depth: Int) {
            if (i < 0 || i >= entries.size || depth > 64) return
            val e = entries[i]
            walk(e.left, depth + 1)
            out.add(e)
            walk(e.right, depth + 1)
        }
        walk(storage.child, 0)
        return out
    }

    val root: Entry get() = entries.first { it.type == 5 }

    fun find(vararg path: String): Entry? {
        var cur = root
        for (p in path) {
            cur = children(cur).firstOrNull { it.name.equals(p, ignoreCase = true) } ?: return null
        }
        return cur
    }

    fun read(e: Entry): ByteArray =
        if (e.size < miniCutoff && e.type == 2) miniChain(e.start, e.size) else chain(e.start, e.size)

    fun stream(vararg path: String): ByteArray? = find(*path)?.let { read(it) }

    fun listStreams(): List<String> = children(root).filter { it.type == 2 }.map { it.name }

    companion object {
        fun isCfb(b: ByteArray): Boolean =
            b.size > 512 && b[0] == 0xD0.toByte() && b[1] == 0xCF.toByte() && b[2] == 0x11.toByte() && b[3] == 0xE0.toByte()

        fun open(file: File): Cfb {
            if (file.length() > 300L * 1024 * 1024) throw DocException("파일이 너무 큽니다.")
            return Cfb(file.readBytes())
        }

        fun le32(b: ByteArray, o: Int): Int =
            (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
                ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

        fun le16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    }
}
