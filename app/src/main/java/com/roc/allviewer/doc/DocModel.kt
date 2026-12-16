package com.roc.allviewer.doc

/**
 * 모든 문서 형식(Word·Excel·PPT·HWP)을 읽어 담는 공통 문서 모델.
 * 파서는 이 모델을 만들고, DocRenderer 가 이 모델을 PDF 쪽으로 그린다.
 */
class Run(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val size: Float = 0f,      // pt, 0 = 기본 크기
    val color: Int = 0         // ARGB, 0 = 기본 색
)

class Para(
    val runs: MutableList<Run> = ArrayList(),
    var align: Int = ALIGN_LEFT,
    var heading: Int = 0,      // 0 = 본문, 1~3 = 제목 단계
    var bullet: String? = null,
    var indent: Float = 0f
) {
    val text: String get() = runs.joinToString("") { it.text }
    fun isBlank(): Boolean = runs.all { it.text.isBlank() }
    fun add(text: String, bold: Boolean = false, size: Float = 0f): Para {
        if (text.isNotEmpty()) runs.add(Run(text, bold = bold, size = size))
        return this
    }

    companion object {
        const val ALIGN_LEFT = 0
        const val ALIGN_CENTER = 1
        const val ALIGN_RIGHT = 2
        const val ALIGN_JUSTIFY = 3

        fun of(text: String, bold: Boolean = false, size: Float = 0f, heading: Int = 0): Para {
            val p = Para(heading = heading)
            p.add(text, bold, size)
            return p
        }
    }
}

class Cell(
    val paras: List<Para>,
    val bold: Boolean = false,
    val fill: Int = 0,
    val alignRight: Boolean = false,
    /** 가로 정렬(-1 = alignRight 를 따름, 그 밖에는 Para.ALIGN_*) */
    val align: Int = -1,
    /** 테두리: 1 왼쪽, 2 위, 4 오른쪽, 8 아래 */
    val borders: Int = 0,
    val borderColor: Int = 0xFF000000.toInt(),
    /** 옆 칸으로 넘쳐 보여도 되는 글(엑셀처럼 줄바꿈하지 않음) */
    val noWrap: Boolean = false
) {
    val text: String get() = paras.joinToString("\n") { it.text }

    companion object {
        fun of(text: String, bold: Boolean = false, fill: Int = 0, alignRight: Boolean = false) =
            Cell(listOf(Para.of(text, bold)), bold, fill, alignRight)
    }
}

sealed class Block

class ParaBlock(val para: Para) : Block()

/**
 * 표. colWidths(pt)가 있으면 그 폭을 쓴다(엑셀 열 너비).
 * lightGrid = 엑셀처럼 옅은 눈금선 + 칸마다 지정한 진한 테두리.
 */
class TableBlock(
    val rows: List<List<Cell>>,
    val grid: Boolean = true,
    val colWidths: FloatArray? = null,
    val lightGrid: Boolean = false,
    val headRows: Int = 0
) : Block()

class ImageBlock(val data: ByteArray, val widthPt: Float = 0f, val heightPt: Float = 0f) : Block()

object PageBreakBlock : Block()

class Shape(
    val x: Float, val y: Float, val w: Float, val h: Float,   // pt
    val paras: List<Para> = emptyList(),
    val fill: Int = 0,
    val image: ByteArray? = null,
    val border: Int = 0
)

class Slide(val shapes: List<Shape>)

class DocModel(
    val blocks: List<Block> = emptyList(),
    val landscape: Boolean = false,
    val slides: List<Slide> = emptyList(),
    val slideW: Float = 960f,
    val slideH: Float = 540f
) {
    val isSlides: Boolean get() = slides.isNotEmpty()
}

class DocException(message: String) : Exception(message)
