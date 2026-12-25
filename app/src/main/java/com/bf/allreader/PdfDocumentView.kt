package com.bf.allreader

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.AttributeSet
import android.util.LruCache
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 문서 보기 화면.
 * - 이어 보기: 쪽을 세로로 이어 보여 준다(100% = 줄 폭을 화면 폭에 맞춘 크기).
 * - 슬라이드: 한 장(또는 두 쪽 한 묶음)을 화면에 꽉 맞추고 좌우로 밀어 넘긴다.
 * - 두 쪽 보기: 한 줄에 두 쪽을 나란히 놓는다(가로 화면용).
 * - 확대 25%(슬라이드는 100%) ~ 5000%. 보이는 부분만 512×512 조각으로 다시 그린다.
 */
class PdfDocumentView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface Listener {
        fun onLoaded(pageCount: Int)
        fun onPageChanged(page: Int)
        fun onZoomChanged(zoom: Float)
        fun onError(message: String)
        /** 두 번 눌렀을 때(전체 화면 전환) */
        fun onDoubleTap() {}
        /** 좌우 스와이프로 앞·뒤 파일로 넘어갈 때(dir: +1 다음 파일, -1 이전 파일) */
        fun onFileSlide(dir: Int): Boolean = false
        /** 이미지 가로/세로 독립 비율 변형 상태 표시 */
        fun onStretchChanged(label: String) {}
        /** 길게 눌렀을 때(글자 복사), page = 누른 쪽 번호(0부터) */
        fun onLongPress(page: Int) {}
        /** AI 선명하게 진행 상태(null = 숨김) */
        fun onAiStatus(msg: String?) {}
        /** 암호가 필요할 때(wrong = 앞서 넣은 암호가 틀림) */
        fun onPasswordNeeded(wrong: Boolean) {}
        /** 문서 안 링크를 눌렀을 때: 인터넷 주소 */
        fun onLinkUri(uri: String) {}
        /** 메모 도구로 빈 곳을 눌렀을 때(새 메모) */
        fun onMemoNew(page: Int, x: Float, y: Float) {}
        /** 있는 메모를 눌렀을 때 */
        fun onMemoTap(memo: Memo) {}
        /** 표시(펜·메모)가 바뀌었을 때 */
        fun onAnnotChanged() {}
    }

    companion object {
        const val MIN_ZOOM = 0.25f
        const val MAX_ZOOM = 50f
        private const val TILE = 512
    }

    /** 찾기 결과 한 곳: 쪽 번호와 쪽 안의 위치(PDF 점 단위, 왼쪽 위 원점) */
    class Hit(val page: Int, val rect: RectF)

    var listener: Listener? = null

    /** 야간 모드: 쪽 색을 반전해 어둡게 보여 준다. (nightInvert=false면 배경만 어둡게, 이미지 원본 유지) */
    var night = false
        set(v) {
            field = v
            applyNightPaint()
        }

    var nightInvert = true
        set(v) {
            if (field == v) return
            field = v
            applyNightPaint()
        }

    private fun applyNightPaint() {
        val v = night
        val f = if (v && nightInvert) ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    -0.87f, 0f, 0f, 0f, 235f,
                    0f, -0.87f, 0f, 0f, 235f,
                    0f, 0f, -0.87f, 0f, 235f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        ) else null
        bmpPaint.colorFilter = f
        pagePaint.color = if (v) 0xFF141414.toInt() else Color.WHITE
        borderPaint.color = if (v) 0xFF3A3A3A.toInt() else 0xFFC9D3E2.toInt()
        setBackgroundColor(if (v) 0xFF000000.toInt() else context.getColor(R.color.viewer_bg))
        invalidate()
    }

    /** 화면 표시 방식: true = 전체화면(화면 가득 채움), false = 일반화면(원본 전체가 잘리지 않고 다 보임) */
    var fullDisplay: Boolean = true

    /** 가로·세로 비율 자유 변형(이미지 두 손가락 수직/수평 ±10° 핀치, 기본 꺼짐) */
    var freeStretch: Boolean = false
    private var stretchX: Float = 1.0f
    private var stretchY: Float = 1.0f

    /** 확대 고정: 두 손가락 확대·축소를 막는다(확대 단추로는 바꿀 수 있음). */
    var zoomLocked = false

    /** 슬라이드 보기(한 장씩 넘기기) */
    var slideMode = false
        set(v) {
            if (field == v) return
            field = v
            relayout()
        }

    /** 두 쪽 나란히 보기 */
    var spread = false
        set(v) {
            if (field == v) return
            field = v
            relayout()
        }

    // ---- 형광펜·펜·메모 ----
    var annot: AnnotStore? = null
        set(v) { field = v; invalidate() }
    /** 0 없음, 1 펜, 2 형광펜, 3 메모, 4 지우개 */
    var annotTool = 0
        set(v) { field = v; drawing = null; invalidate() }
    var penColor = 0xFF1F2430.toInt()
    var hlColor = 0xFFFFD400.toInt()
    private var drawing: ArrayList<Float>? = null
    private var drawPage = -1
    private var drawDownX = 0f
    private var drawDownY = 0f
    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val memoPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val inkPath = android.graphics.Path()
    private val dp = resources.displayMetrics.density

    private var hits: List<Hit> = emptyList()
    private var hitIndex = -1
    private val hitPaint = Paint().apply { color = 0x66FFC400 }
    private val hitNowPaint = Paint().apply { color = 0x88FF6D00.toInt() }
    var zoom = 1f
        private set
    var currentPage = 0
        private set
    val pageCount: Int get() = pageW.size

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 쪽 그리기 엔진(새 PDF 엔진 / 기본 PDF 엔진 / 그림) */
    @Volatile private var engine: PageEngine? = null
    val engineKind: String get() = engine?.kind ?: ""
    val isImage: Boolean get() = engine is ImageEngine
    /** 글자 찾기·꺼내기를 이 휴대폰·이 문서에서 쓸 수 있는지 */
    val supportsText: Boolean get() = engine?.supportsText == true

    /** 그림 1화소 = 화면 1화소 가 되는 배율(그림 보기일 때만) */
    val nativeZoom: Float?
        get() {
            val e = engine as? ImageEngine ?: return null
            return if (baseW.isNotEmpty() && baseW[0] > 0f) e.img.width.toFloat() / baseW[0] else null
        }

    // ---- AI 선명하게(그림) ----
    var aiEnabled = false
        set(v) {
            field = v
            aiGen++
            aiLastKey = ""
            if (!v) {
                mainHandler.removeCallbacks(aiRunnable)
                aiBitmap?.recycle(); aiBitmap = null; listener?.onAiStatus(null); invalidate()
            } else scheduleAi()
        }
    private var aiBitmap: Bitmap? = null
    private val aiRect = RectF()          // aiBitmap 이 덮는 그림 영역(그림 화소 좌표)
    @Volatile private var aiGen = 0
    private val aiExecutor = Executors.newSingleThreadExecutor()
    private val aiRunnable = Runnable { runAi() }
    @Volatile private var released = false

    // ---- 배치 ----
    private var pageW = FloatArray(0)      // 쪽 원래 크기(점)
    private var pageH = FloatArray(0)
    private var baseX = FloatArray(0)      // 배율 1 에서 쪽 위치·크기(화면 화소)
    private var baseTop = DoubleArray(0)
    private var baseW = FloatArray(0)
    private var baseH = FloatArray(0)
    private var pageRow = IntArray(0)      // 쪽 → 줄
    private var rowFirst = IntArray(0)     // 줄 → 첫 쪽
    private var rowTop = DoubleArray(0)    // 줄 윗변(배율 1)
    private var rowH = FloatArray(0)       // 줄 실제 높이(가로 화면 세로 문서는 폭 맞춤 높이)
    private var totalBaseH = 0.0
    private var layoutWidth = 0
    private var layoutHeight = 0
    private var slotH = 0f                 // 슬라이드 한 칸 높이(= 화면 높이)
    private var currentRow = 0
    private var currentStop = 0            // 슬라이드 한 쪽 안의 현재 구간 번호(0 = 맨 위)
    private val gap = 8f * resources.displayMetrics.density

    private var sx = 0.0
    private var sy = 0.0
    private var liveZoom = false

    /** 좌우로 밀린 양(이어 보기: 고무줄 효과, 슬라이드: 넘기는 중인 거리) */
    private var rubberX = 0f
    private var rubberAnimator: ValueAnimator? = null
    private var flingDir = 0               // 슬라이드에서 빠르게 튕긴 방향(-1 이전, +1 다음)

    @Volatile private var wantedZoomKey = 0
    @Volatile private var visFirst = 0
    @Volatile private var visLast = -1

    private val memKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
    private val tileCache = object : LruCache<String, Bitmap>(max(16 * 1024, memKb / 4)) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val thumbCache = object : LruCache<Int, Bitmap>(max(8 * 1024, memKb / 8)) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount / 1024
    }
    private val pendingTiles = HashSet<String>()
    private val pendingThumbs = HashSet<Int>()

    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val pagePaint = Paint().apply { color = Color.WHITE }
    private val borderPaint = Paint().apply {
        color = 0xFFC9D3E2.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val dst = RectF()

    private val scroller = OverScroller(context)
    private var zoomAnimator: ValueAnimator? = null

    private fun minZoom(): Float = when {
        isImage -> min(MIN_ZOOM, imageDefaultZoom())
        slideMode -> 1f
        else -> MIN_ZOOM
    }
    private fun atFit(): Boolean = if (isImage) zoom <= imageDefaultZoom() + 0.05f else zoom <= 1.02f

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            private var fx = 0f
            private var fy = 0f
            private var pinchAxis = 0 // 1: 가로 ±10°, 2: 세로 ±10°, 3: 전체 비율 유지
            private var prevSpanX = 1f
            private var prevSpanY = 1f

            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                if (zoomLocked && annotTool == 0) return false
                liveZoom = true
                scroller.forceFinished(true)
                fx = detector.focusX; fy = detector.focusY
                if (isImage && freeStretch && annotTool == 0) {
                    val dx = abs(detector.currentSpanX).toDouble()
                    val dy = abs(detector.currentSpanY).toDouble()
                    val deg = Math.toDegrees(kotlin.math.atan2(dy, dx))
                    pinchAxis = when {
                        deg <= 10.0 -> 1
                        deg >= 80.0 -> 2
                        else -> 3
                    }
                } else {
                    pinchAxis = 3
                }
                prevSpanX = max(1f, detector.currentSpanX)
                prevSpanY = max(1f, detector.currentSpanY)
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (!zoomLocked) {
                    when (pinchAxis) {
                        1 -> {
                            val curX = max(1f, detector.currentSpanX)
                            val factor = (curX / prevSpanX).coerceIn(0.85f, 1.15f)
                            prevSpanX = curX
                            stretchX = (stretchX * factor).coerceIn(0.5f, 2.0f)
                            if (stretchX in 0.96f..1.04f) stretchX = 1.0f
                            listener?.onStretchChanged("가로 ${(stretchX * 100f).roundToInt()}%")
                            invalidate()
                        }
                        2 -> {
                            val curY = max(1f, detector.currentSpanY)
                            val factor = (curY / prevSpanY).coerceIn(0.85f, 1.15f)
                            prevSpanY = curY
                            stretchY = (stretchY * factor).coerceIn(0.5f, 2.0f)
                            if (stretchY in 0.96f..1.04f) stretchY = 1.0f
                            listener?.onStretchChanged("세로 ${(stretchY * 100f).roundToInt()}%")
                            invalidate()
                        }
                        else -> zoomAt(zoom * detector.scaleFactor, detector.focusX, detector.focusY)
                    }
                }
                // 그리기 중에는 두 손가락으로 화면을 옮긴다
                if (annotTool != 0 && !(slideMode && atFit())) scrollByPx(fx - detector.focusX, fy - detector.focusY)
                fx = detector.focusX; fy = detector.focusY
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                pinchAxis = 0
                liveZoom = false
                invalidate()
            }
        })

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                scroller.forceFinished(true)
                rubberAnimator?.cancel()
                flingDir = 0
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (scaleDetector.isInProgress || baseTop.isEmpty()) return
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                listener?.onLongPress(pageAtPoint(e.x, e.y)?.first ?: currentPage)
            }

            override fun onScroll(
                e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float
            ): Boolean {
                if (scaleDetector.isInProgress) return false
                scrollByPx(distanceX, distanceY)
                return true
            }

            override fun onFling(
                e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float
            ): Boolean {
                if (scaleDetector.isInProgress) return false
                if (slideMode && atFit()) {
                    if (abs(velocityX) > abs(velocityY) && abs(velocityX) > 600f) flingDir = if (velocityX < 0) 1 else -1
                    return true
                }
                if (!slideMode && (isImage || maxScrollX() <= 0.0) && atFit()) {
                    if (abs(velocityX) > abs(velocityY) * 1.4f && abs(velocityX) > 900f) {
                        flingDir = if (velocityX < 0) 1 else -1
                        return true
                    }
                }
                scroller.fling(
                    sx.toInt(), sy.toInt(), (-velocityX).toInt(), (-velocityY).toInt(),
                    0, maxScrollX().toInt().coerceAtLeast(0),
                    minScrollY().coerceAtMost(2.0e9).toInt(), maxScrollY().coerceAtMost(2.0e9).toInt().coerceAtLeast(0)
                )
                postInvalidateOnAnimation()
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                onTap(e.x, e.y)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                listener?.onDoubleTap()
                return true
            }
        })

    init {
        setBackgroundColor(context.getColor(R.color.viewer_bg))
    }

    // ---------------- 문서 열기·닫기 ----------------

    /**
     * PDF 열기. opener 는 열 때마다 새 파일 손잡이를 돌려준다(암호를 다시 넣거나 엔진을 바꿀 때 다시 씀).
     * 새 엔진(pdfium)으로 먼저 열고, 안 되면 안드로이드 기본 엔진으로 연다.
     */
    fun open(opener: () -> ParcelFileDescriptor, password: String? = null) {
        executor.execute {
            var eng: PageEngine? = null
            var pdfiumError: Throwable? = null
            try {
                eng = PdfiumEngine.open(context, opener(), password)
            } catch (t: Throwable) {
                if (PdfiumEngine.isPasswordError(t)) {
                    mainHandler.post { if (!released) listener?.onPasswordNeeded(password != null) }
                    return@execute
                }
                pdfiumError = t
            }
            if (eng == null) {
                try {
                    eng = AndroidPdfEngine(opener())
                } catch (e: SecurityException) {
                    postError("암호가 걸린 PDF입니다. 이 휴대폰에서는 새 PDF 엔진을 쓸 수 없어 열 수 없습니다.")
                    return@execute
                } catch (t: Throwable) {
                    postError(
                        if (pdfiumError is UnsatisfiedLinkError) "이 휴대폰에서는 PDF 엔진을 불러오지 못해 열 수 없습니다."
                        else "이 PDF를 열 수 없습니다. 파일이 손상되었을 수 있습니다."
                    )
                    return@execute
                }
            }
            loaded(eng)
        }
    }

    /** 그림 파일 열기(원본에서 바로 부분 읽기) */
    fun openImage(file: java.io.File) {
        executor.execute {
            try {
                loaded(ImageEngine(ImageSource.open(file)))
            } catch (e: com.bf.allreader.doc.DocException) {
                postError(e.message ?: "그림을 열 수 없습니다.")
            } catch (e: OutOfMemoryError) {
                postError("그림이 너무 커서 열 수 없습니다.")
            } catch (e: Throwable) {
                postError("그림 파일을 열 수 없습니다. 손상되었거나 이 휴대폰이 지원하지 않는 그림입니다.")
            }
        }
    }

    /** 작업 스레드에서 호출: 쪽 크기를 읽어 화면에 넘긴다. */
    private fun loaded(eng: PageEngine) {
        val n = eng.pageCount
        if (n <= 0) {
            eng.close()
            postError("쪽이 없는 문서입니다.")
            return
        }
        val w = FloatArray(n) { eng.width(it) }
        val h = FloatArray(n) { eng.height(it) }
        engine = eng
        mainHandler.post {
            if (released) return@post
            pageW = w
            pageH = h
            rubberX = 0f
            stretchX = 1.0f
            stretchY = 1.0f
            computeLayout()
            if (isImage) applyImageFillCenter()
            listener?.onLoaded(n)
            listener?.onZoomChanged(zoom)
            updateCurrentPage(true)
            invalidate()
        }
    }

    private fun postError(message: String) {
        mainHandler.post { if (!released) listener?.onError(message) }
    }

    fun release() {
        released = true
        zoomAnimator?.cancel()
        rubberAnimator?.cancel()
        aiGen++
        mainHandler.removeCallbacks(aiRunnable)
        aiExecutor.shutdownNow()
        aiBitmap?.recycle()
        aiBitmap = null
        executor.execute {
            try {
                engine?.close()
            } catch (e: Throwable) {
            }
            engine = null
        }
        executor.shutdown()
    }

    // ---------------- 배치 계산 ----------------

    private fun relayout() {
        if (pageW.isEmpty() || width <= 0) return
        if (isImage) {
            rubberX = 0f
            computeLayout()
            applyImageFillCenter()
            return
        }
        val page = currentPage
        zoom = max(zoom, minZoom())
        if (slideMode) zoom = 1f
        rubberX = 0f
        computeLayout()
        listener?.onZoomChanged(zoom)
        goToPage(page)
    }

    private fun computeLayout() {
        val n = pageW.size
        if (width <= 0 || height <= 0 || n == 0) return
        layoutWidth = width
        layoutHeight = height
        val per = if (spread && n > 1) 2 else 1
        val rows = (n + per - 1) / per
        baseX = FloatArray(n); baseTop = DoubleArray(n); baseW = FloatArray(n); baseH = FloatArray(n)
        pageRow = IntArray(n); rowFirst = IntArray(rows); rowTop = DoubleArray(rows); rowH = FloatArray(rows)
        val W = width.toFloat()
        slotH = height.toFloat()
        val isLand = width > height
        if (isImage && n == 1) {
            // 이미지: 여백 없이 화면 폭 기준 기본 크기 계산(실제 표시 배율은 imageFillZoom으로 화면 가득 채움)
            val fitWidthH = W * pageH[0] / pageW[0]
            rowFirst[0] = 0
            rowTop[0] = 0.0
            rowH[0] = fitWidthH
            pageRow[0] = 0
            baseW[0] = W
            baseH[0] = fitWidthH
            baseX[0] = 0f
            baseTop[0] = 0.0
            totalBaseH = fitWidthH.toDouble()
            tileCache.evictAll()
            thumbCache.evictAll()
            clampScroll()
            return
        }
        var y = if (slideMode) 0.0 else gap.toDouble()
        for (r in 0 until rows) {
            val a = r * per
            val b = min(n, a + per)
            rowFirst[r] = a
            var aspect = 0f
            for (i in a until b) aspect += pageW[i] / pageH[i]
            val cnt = b - a
            val fitWidthH = W * pageH[a] / pageW[a]
            val tallSlideInLand = fullDisplay && slideMode && isLand && per == 1 && fitWidthH > slotH * 1.15f
            val h: Float
            if (!fullDisplay && per == 1) {
                // 일반화면: 가로·세로 모두 한 페이지 전체가 잘리지 않고 한 화면에 온전히 보이도록 맞춤
                h = min(fitWidthH, max(120f, slotH - gap * 2))
            } else if (tallSlideInLand) {
                // 전체화면 가로 모드에서 세로로 긴 문서(A4 PDF/PPT 등): 화면 가로 폭에 꽉 차게 크게 표시
                h = fitWidthH
            } else if (slideMode) {
                h = min((W - gap * (cnt + 1)) / aspect, slotH - gap * 2)
            } else if (per == 1) {
                h = fitWidthH                        // 한 쪽 줄: 쪽 폭 = 화면 폭(가로 모드에서도 크게 표시)
            } else {
                h = (W - gap * (cnt + 1)) / aspect
            }
            var rowW = 0f
            for (i in a until b) rowW += h * pageW[i] / pageH[i]
            rowW += gap * (cnt - 1)
            val xStart = if (fullDisplay && per == 1 && (!slideMode || tallSlideInLand)) 0f else (W - rowW) / 2f
            val top = if (slideMode && !tallSlideInLand) y + (slotH - h) / 2.0 else y
            val rHeight = if (slideMode && !tallSlideInLand) slotH else h
            rowTop[r] = y
            rowH[r] = rHeight
            var x = xStart
            for (i in a until b) {
                pageRow[i] = r
                baseW[i] = h * pageW[i] / pageH[i]
                baseH[i] = h
                baseX[i] = x
                baseTop[i] = top
                x += baseW[i] + gap
            }
            y += rHeight + if (slideMode && !tallSlideInLand) 0.0 else gap.toDouble()
        }
        totalBaseH = y
        tileCache.evictAll()
        thumbCache.evictAll()
        clampScroll()
    }

    /** 슬라이드 모드에서 r번째 줄을 좌우로 넘길 때의 세로 위치 목록(화면 높이 98% 전진 = 2% 중복으로 줄 잘림 방지) */
    private fun slideStops(r: Int): List<Double> {
        if (r !in rowTop.indices || r !in rowH.indices || height <= 0) return listOf(0.0)
        val top = rowTop[r]
        val h = height.toDouble()
        val step = h * 0.98
        val maxOff = max(0.0, rowH[r].toDouble() - h)
        if (maxOff <= 12.0) return listOf(top)
        val out = ArrayList<Double>()
        var off = 0.0
        while (true) {
            out.add(top + off)
            val remain = maxOff - off
            if (remain <= 12.0) break
            if (remain <= step) {
                if (remain > h * 0.05) out.add(top + maxOff)
                break
            }
            off += step
        }
        return out
    }

    private fun contentW(): Double = width.toDouble() * zoom
    private fun contentH(): Double = totalBaseH * zoom
    private fun offX(): Double = if (contentW() < width) (width - contentW()) / 2.0 else 0.0
    private fun offY(): Double = if (!slideMode && contentH() < height) (height - contentH()) / 2.0 else 0.0
    private fun maxScrollX(): Double = max(0.0, contentW() - width)
    private fun minScrollY(): Double =
        if (slideMode && rowTop.isNotEmpty()) rowTop[currentRow.coerceIn(0, rowTop.size - 1)] * zoom else 0.0
    private fun maxScrollY(): Double =
        if (slideMode && rowTop.isNotEmpty() && rowH.isNotEmpty()) {
            val r = currentRow.coerceIn(0, rowTop.size - 1)
            minScrollY() + max(0.0, rowH[r].toDouble() * zoom - height)
        } else max(0.0, contentH() - height)

    private fun clampScroll() {
        sx = sx.coerceIn(0.0, maxScrollX())
        sy = sy.coerceIn(minScrollY(), max(minScrollY(), maxScrollY()))
    }

    private fun scrollByPx(dx: Float, dy: Float) {
        if (slideMode && atFit()) {
            // 슬라이드: 손가락을 따라 장(또는 구간)이 좌우로 밀린다(놓으면 넘기거나 되돌아감)
            val limit = width.toFloat()
            var d = -dx
            val r = currentRow.coerceIn(0, max(0, rowFirst.size - 1))
            val stops = slideStops(r)
            val atVeryStart = r == 0 && currentStop <= 0
            val atVeryEnd = r == rowFirst.size - 1 && currentStop >= stops.size - 1
            if ((atVeryStart && rubberX + d > 0) || (atVeryEnd && rubberX + d < 0)) d *= 0.35f
            rubberX = (rubberX + d).coerceIn(-limit, limit)
            invalidate()
            return
        }
        if (maxScrollX() <= 0.0) {
            val limit = width * 0.3f
            rubberX = (rubberX - dx * 0.5f).coerceIn(-limit, limit)
        } else if (rubberX != 0f) {
            rubberX = 0f
        }
        sx += dx
        sy += dy
        clampScroll()
        updateCurrentPage(false)
        invalidate()
    }

    // ---------------- 확대 ----------------

    private fun zoomAt(newZoom: Float, fx: Float, fy: Float) {
        if (pageW.isEmpty() || layoutWidth == 0) return
        val z = newZoom.coerceIn(minZoom(), MAX_ZOOM)
        if (slideMode && rubberX != 0f) rubberX = 0f
        val bx = (fx - offX() + sx) / zoom
        val by = (fy - offY() + sy) / zoom
        zoom = z
        sx = bx * zoom - fx + offX()
        sy = by * zoom - fy + offY()
        clampScroll()
        listener?.onZoomChanged(zoom)
        updateCurrentPage(false)
        invalidate()
    }

    fun setZoomCentered(z: Float) = zoomAt(z, width / 2f, height / 2f)

    /** 이미지의 기본 배율: 전체화면이면 화면 가득 채움, 일반화면이면 전체 원본이 잘리지 않게 맞춤 */
    private fun imageDefaultZoom(): Float {
        if (!isImage || baseH.isEmpty() || width <= 0 || height <= 0) return 1f
        val bh = baseH[0]
        if (bh <= 0f) return 1f
        return if (fullDisplay) {
            if (bh < height) (height.toFloat() / bh).coerceIn(1f, MAX_ZOOM) else 1f
        } else {
            if (bh > height) (height.toFloat() / bh).coerceIn(0.2f, 1f) else 1f
        }
    }

    /** 이미지를 설정(전체화면/일반화면)에 맞게 기본 배율 + 정중앙 정렬 */
    private fun applyImageFillCenter() {
        if (!isImage || baseH.isEmpty() || width <= 0 || height <= 0) return
        zoom = imageDefaultZoom()
        sx = max(0.0, (contentW() - width) / 2.0)
        sy = max(0.0, (contentH() - height) / 2.0)
        clampScroll()
        listener?.onZoomChanged(zoom)
        invalidate()
    }

    /** 화면 회전 시 이전 줌/작은 화면/비율 변형 상태를 초기화하고 새 화면에 가득 맞춤 */
    fun resetZoomToFullWidth() {
        zoomAnimator?.cancel()
        stretchX = 1.0f
        stretchY = 1.0f
        if (pageW.isEmpty() || width <= 0) {
            zoom = 1f
            invalidate()
            return
        }
        if (isImage) {
            computeLayout()
            applyImageFillCenter()
        } else {
            zoom = 1f
            val page = currentPage
            computeLayout()
            goToPage(page)
        }
    }

    fun animateZoomCentered(z: Float) = animateZoom(z, width / 2f, height / 2f)

    fun beginLiveZoom() {
        liveZoom = true
    }

    fun endLiveZoom() {
        liveZoom = false
        invalidate()
    }

    fun animateZoom(target: Float, fx: Float, fy: Float) {
        zoomAnimator?.cancel()
        val t = target.coerceIn(minZoom(), MAX_ZOOM)
        val a = ValueAnimator.ofFloat(zoom, t)
        a.duration = 220
        a.addUpdateListener { zoomAt(it.animatedValue as Float, fx, fy) }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                liveZoom = false
                invalidate()
            }
        })
        liveZoom = true
        zoomAnimator = a
        a.start()
    }

    // ---------------- 쪽 이동 ----------------

    fun goToPage(page: Int) {
        if (baseTop.isEmpty()) return
        val p = page.coerceIn(0, baseTop.size - 1)
        scroller.forceFinished(true)
        if (slideMode) {
            currentRow = pageRow[p]
            currentStop = 0
            zoom = 1f
            rubberX = 0f
            sx = 0.0
            sy = rowTop[currentRow]
            listener?.onZoomChanged(zoom)
        } else {
            sy = (baseTop[p] - gap) * zoom
        }
        clampScroll()
        updateCurrentPage(true)
        invalidate()
    }

    /** 슬라이드: 다음(+1)·이전(-1) 구간(또는 다음·이전 쪽/파일)으로 넘긴다. 넘길 구간이 없으면 앞/뒤 파일로 전환 */
    fun slideBy(dir: Int): Boolean {
        if (!slideMode || rowFirst.isEmpty()) return false
        if (isImage) {
            val moved = listener?.onFileSlide(dir) ?: false
            if (!moved) animateRubber(0f, null)
            return moved
        }
        val r = currentRow.coerceIn(0, rowFirst.size - 1)
        val curStops = slideStops(r)
        val nextRow: Int
        val nextStop: Int
        val nextSy: Double

        if (dir > 0) {
            if (currentStop + 1 < curStops.size) {
                nextRow = r
                nextStop = currentStop + 1
                nextSy = curStops[nextStop]
            } else if (r + 1 < rowFirst.size) {
                nextRow = r + 1
                nextStop = 0
                nextSy = slideStops(nextRow)[0]
            } else {
                val moved = listener?.onFileSlide(1) ?: false
                if (!moved) animateRubber(0f, null)
                return moved
            }
        } else {
            if (currentStop > 0) {
                nextRow = r
                nextStop = currentStop - 1
                nextSy = curStops[nextStop]
            } else if (r - 1 >= 0) {
                nextRow = r - 1
                val prevStops = slideStops(nextRow)
                nextStop = prevStops.size - 1
                nextSy = prevStops[nextStop]
            } else {
                val moved = listener?.onFileSlide(-1) ?: false
                if (!moved) animateRubber(0f, null)
                return moved
            }
        }

        if (!atFit()) {
            currentRow = nextRow
            currentStop = nextStop
            zoom = 1f
            rubberX = 0f
            sx = 0.0
            sy = nextSy
            listener?.onZoomChanged(zoom)
            clampScroll()
            updateCurrentPage(true)
            invalidate()
            return true
        }
        val out = if (dir > 0) -(width + gap) else (width + gap)
        animateRubber(out) {
            currentRow = nextRow
            currentStop = nextStop
            sx = 0.0
            sy = nextSy
            rubberX = 0f
            clampScroll()
            updateCurrentPage(true)
            invalidate()
        }
        return true
    }

    /** 이전·다음 쪽(이어 보기에서도 동작) */
    fun nextPage() {
        if (slideMode) slideBy(1) else if (rowFirst.isNotEmpty()) {
            val r = min(rowFirst.size - 1, pageRow[currentPage] + 1); goToPage(rowFirst[r])
        }
    }

    fun prevPage() {
        if (slideMode) slideBy(-1) else if (rowFirst.isNotEmpty()) {
            val r = max(0, pageRow[currentPage] - 1); goToPage(rowFirst[r])
        }
    }

    private fun animateRubber(to: Float, end: (() -> Unit)?) {
        rubberAnimator?.cancel()
        val a = ValueAnimator.ofFloat(rubberX, to)
        a.duration = if (end != null) 230 else 200
        a.interpolator = DecelerateInterpolator()
        a.addUpdateListener {
            rubberX = it.animatedValue as Float
            invalidate()
        }
        if (end != null) a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) { end() }
        })
        rubberAnimator = a
        a.start()
    }

    private fun pageAt(yBase: Double): Int {
        var lo = 0
        var hi = rowTop.size - 1
        var r = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (rowTop[mid] <= yBase) {
                r = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return if (rowFirst.isEmpty()) 0 else rowFirst[r]
    }

    /** 화면 좌표 → (쪽 번호, 쪽 안 좌표(점)). 쪽 밖이면 null */
    private fun pageAtPoint(x: Float, y: Float): Pair<Int, RectF>? {
        if (baseTop.isEmpty()) return null
        val left0 = (offX() - sx).toFloat() + rubberX
        val oy = offY() - sy
        val first = pageAt(max(0.0, (y - oy) / zoom))
        val r = pageRow[first]
        val last = if (r + 1 < rowFirst.size) rowFirst[r + 1] else baseTop.size
        for (i in first until last) {
            val l = left0 + baseX[i] * zoom
            val t = (baseTop[i] * zoom + oy).toFloat()
            val w = baseW[i] * zoom
            val h = baseH[i] * zoom
            if (x in l..(l + w) && y in t..(t + h)) {
                val k = pageW[i] / w
                val px = (x - l) * k
                val py = (y - t) * k
                return Pair(i, RectF(px, py, px, py))
            }
        }
        return null
    }

    private fun updateCurrentPage(force: Boolean) {
        if (baseTop.isEmpty()) return
        var p = if (slideMode) rowFirst[currentRow.coerceIn(0, rowFirst.size - 1)]
        else pageAt((sy + height / 2.0 - offY()) / zoom)
        if (!slideMode && maxScrollY() > 0.0 && sy >= maxScrollY() - 1.0) p = rowFirst[rowFirst.size - 1]
        if (!slideMode) currentRow = pageRow[p]
        if (force || p != currentPage) {
            currentPage = p
            listener?.onPageChanged(p)
        }
    }

    // ---------------- 누르기 ----------------

    private fun onTap(x: Float, y: Float) {
        annot?.let { st -> memoAt(x, y, st)?.let { listener?.onMemoTap(it); return } }
        val hit = pageAtPoint(x, y)
        val eng = engine
        if (hit != null && eng != null && eng !is ImageEngine) {
            val (page, pt) = hit
            executor.execute {
                val link = try {
                    eng.links(page).firstOrNull { it.rect.contains(pt.left, pt.top) }
                } catch (t: Throwable) {
                    null
                }
                mainHandler.post {
                    if (released) return@post
                    when {
                        link?.uri != null -> listener?.onLinkUri(link.uri)
                        link?.destPage != null -> goToPage(link.destPage)
                        else -> edgeTap(x)
                    }
                }
            }
        } else edgeTap(x)
    }

    /** 슬라이드에서 화면 왼쪽·오른쪽 끝을 누르면 넘긴다. */
    private fun edgeTap(x: Float) {
        if (!slideMode) return
        if (x < width * 0.18f) slideBy(-1) else if (x > width * 0.82f) slideBy(1)
    }

    // ---------------- 화면 처리 ----------------

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (pageW.isEmpty()) return
        if (isImage && (w != layoutWidth || h != layoutHeight)) {
            computeLayout()
            applyImageFillCenter()
            return
        }
        val page = currentPage
        if (w != layoutWidth || (slideMode && h != layoutHeight)) {
            computeLayout()
            goToPage(page)
        } else {
            clampScroll()
            invalidate()
        }
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            sx = scroller.currX.toDouble()
            sy = scroller.currY.toDouble()
            clampScroll()
            updateCurrentPage(false)
            postInvalidateOnAnimation()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (annotTool != 0) {
            scaleDetector.onTouchEvent(event)
            annotTouch(event)
            return true
        }
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            springBack()
        }
        return true
    }

    /** 그리기 도구: 한 손가락 = 그리기·메모·지우기, 두 손가락 = 확대·이동 */
    private fun annotTouch(e: MotionEvent) {
        val st = annot ?: return
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                drawDownX = e.x; drawDownY = e.y
                val hit = pageAtPoint(e.x, e.y)
                drawPage = hit?.first ?: -1
                if (hit != null && (annotTool == 1 || annotTool == 2)) {
                    drawing = arrayListOf(hit.second.left, hit.second.top)
                } else if (hit != null && annotTool == 4) eraseAt(e.x, e.y, st)
            }
            MotionEvent.ACTION_POINTER_DOWN -> { drawing = null; drawPage = -1; invalidate() }
            MotionEvent.ACTION_MOVE -> {
                if (e.pointerCount > 1 || drawPage < 0) return
                val d = drawing
                if (d != null) {
                    val pt = toPage(drawPage, e.x, e.y)
                    val lx = d[d.size - 2]; val ly = d[d.size - 1]
                    if (abs(pt.first - lx) + abs(pt.second - ly) > 0.6f) { d.add(pt.first); d.add(pt.second); invalidate() }
                } else if (annotTool == 4) eraseAt(e.x, e.y, st)
            }
            MotionEvent.ACTION_UP -> {
                val d = drawing
                drawing = null
                if (drawPage < 0) return
                val tap = abs(e.x - drawDownX) + abs(e.y - drawDownY) < 12 * dp
                if (d != null && d.size >= 4) {
                    val hl = annotTool == 2
                    val k = baseW[drawPage] * zoom / pageW[drawPage]          // 화면 화소 / 점
                    val w = (if (hl) 16f else 2.6f) * dp / k
                    st.add(Stroke(drawPage, hl, if (hl) hlColor else penColor, w, d.toFloatArray()))
                    listener?.onAnnotChanged()
                } else if (annotTool == 3 && tap) {
                    val m = memoAt(e.x, e.y, st)
                    if (m != null) listener?.onMemoTap(m) else {
                        val pt = toPage(drawPage, e.x, e.y)
                        listener?.onMemoNew(drawPage, pt.first, pt.second)
                    }
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { drawing = null; invalidate() }
        }
    }

    private fun pageLeftTop(i: Int): Pair<Float, Float> {
        val left0 = (offX() - sx).toFloat() + rubberX
        return Pair(left0 + baseX[i] * zoom, (baseTop[i] * zoom + offY() - sy).toFloat())
    }

    private fun toPage(i: Int, x: Float, y: Float): Pair<Float, Float> {
        val (l, t) = pageLeftTop(i)
        val k = pageW[i] / (baseW[i] * zoom)
        return Pair((x - l) * k, (y - t) * k)
    }

    private fun memoAt(x: Float, y: Float, st: AnnotStore): Memo? {
        for (m in st.memos.asReversed()) {
            if (m.page !in baseW.indices) continue
            val (l, t) = pageLeftTop(m.page)
            val k = baseW[m.page] * zoom / pageW[m.page]
            val mx = l + m.x * k; val my = t + m.y * k
            if (abs(x - mx) < 18 * dp && abs(y - my) < 18 * dp) return m
        }
        return null
    }

    private fun eraseAt(x: Float, y: Float, st: AnnotStore) {
        val r = 14 * dp
        memoAt(x, y, st)?.let { st.remove(it); listener?.onAnnotChanged(); invalidate(); return }
        for (s in st.strokes.asReversed()) {
            if (s.page !in baseW.indices) continue
            val (l, t) = pageLeftTop(s.page)
            val k = baseW[s.page] * zoom / pageW[s.page]
            var i = 0
            while (i + 1 < s.pts.size) {
                if (abs(l + s.pts[i] * k - x) < r + s.width * k / 2 && abs(t + s.pts[i + 1] * k - y) < r + s.width * k / 2) {
                    st.remove(s); listener?.onAnnotChanged(); invalidate(); return
                }
                i += 2
            }
        }
    }

    /** 쪽 위에 표시(형광펜 → 펜 → 메모 순) 그리기 */
    private fun drawAnnots(canvas: Canvas, i: Int, left: Float, top: Float, k: Float) {
        val st = annot
        if (st != null) {
            for (pass in 0..1) for (s in st.strokes) {
                if (s.page != i || s.highlight != (pass == 0)) continue
                strokePath(s.pts, left, top, k)
                inkPaint.color = if (s.highlight) (s.color and 0x00FFFFFF) or 0x66000000 else s.color
                inkPaint.strokeWidth = max(1f, s.width * k)
                inkPaint.strokeCap = if (s.highlight) Paint.Cap.SQUARE else Paint.Cap.ROUND
                canvas.drawPath(inkPath, inkPaint)
            }
            for (m in st.memos) {
                if (m.page != i) continue
                val cx = left + m.x * k; val cy = top + m.y * k; val h = 11 * dp
                memoPaint.style = Paint.Style.FILL; memoPaint.color = 0xFFFFC928.toInt()
                canvas.drawRoundRect(cx - h, cy - h, cx + h, cy + h, 3 * dp, 3 * dp, memoPaint)
                memoPaint.style = Paint.Style.STROKE; memoPaint.strokeWidth = 1.4f * dp; memoPaint.color = 0xFF8A6100.toInt()
                canvas.drawRoundRect(cx - h, cy - h, cx + h, cy + h, 3 * dp, 3 * dp, memoPaint)
                for (ln in 0..2) canvas.drawLine(cx - h * 0.55f, cy - h * 0.45f + ln * h * 0.45f, cx + h * 0.55f, cy - h * 0.45f + ln * h * 0.45f, memoPaint)
            }
        }
        val d = drawing
        if (d != null && drawPage == i && d.size >= 4) {
            strokePath(d.toFloatArray(), left, top, k)
            val hl = annotTool == 2
            inkPaint.color = if (hl) (hlColor and 0x00FFFFFF) or 0x66000000 else penColor
            inkPaint.strokeWidth = (if (hl) 16f else 2.6f) * dp
            inkPaint.strokeCap = if (hl) Paint.Cap.SQUARE else Paint.Cap.ROUND
            canvas.drawPath(inkPath, inkPaint)
        }
    }

    private fun strokePath(p: FloatArray, left: Float, top: Float, k: Float) {
        inkPath.reset()
        inkPath.moveTo(left + p[0] * k, top + p[1] * k)
        var j = 2
        while (j + 1 < p.size) { inkPath.lineTo(left + p[j] * k, top + p[j + 1] * k); j += 2 }
        if (p.size == 2) inkPath.lineTo(left + p[0] * k + 0.1f, top + p[1] * k)
    }

    private fun springBack() {
        if (slideMode && atFit()) {
            val dir = when {
                flingDir != 0 -> flingDir
                rubberX < -width * 0.2f -> 1
                rubberX > width * 0.2f -> -1
                else -> 0
            }
            flingDir = 0
            if (dir != 0) slideBy(dir) else if (rubberX != 0f) animateRubber(0f, null)
            return
        }
        if (!slideMode && atFit()) {
            val dir = when {
                flingDir != 0 -> flingDir
                rubberX < -width * 0.22f -> 1
                rubberX > width * 0.22f -> -1
                else -> 0
            }
            flingDir = 0
            if (dir != 0) {
                val moved = listener?.onFileSlide(dir) ?: false
                if (!moved && rubberX != 0f) animateRubber(0f, null)
                return
            }
        } else {
            flingDir = 0
        }
        if (rubberX == 0f) return
        animateRubber(0f, null)
    }

    /**
     * 쪽 글자 꺼내기. 결과는 화면 쪽 스레드에서 돌려준다. 읽을 수 없으면 null.
     */
    fun extractText(page: Int, done: (String?) -> Unit) {
        val eng = engine
        if (released || eng == null || !eng.supportsText) {
            done(null)
            return
        }
        executor.execute {
            val text = try {
                if (page in 0 until eng.pageCount) eng.text(page) else null
            } catch (t: Throwable) {
                null
            }
            mainHandler.post { done(text) }
        }
    }

    /** 목차(없으면 빈 목록) */
    fun loadToc(done: (List<TocItem>) -> Unit) {
        val eng = engine ?: return done(emptyList())
        executor.execute {
            val list = try { eng.toc() } catch (t: Throwable) { emptyList() }
            mainHandler.post { if (!released) done(list) }
        }
    }

    /** 쪽 그림 한 장(쪽 모아 보기용). 폭 w 화소 */
    fun renderThumbnail(page: Int, w: Int, done: (Bitmap?) -> Unit) {
        val eng = engine ?: return done(null)
        if (released) return done(null)
        executor.execute {
            var b: Bitmap? = null
            try {
                if (!released && page in 0 until eng.pageCount) {
                    val h = max(1, (w * pageH[page] / pageW[page]).toInt())
                    b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    b.eraseColor(Color.WHITE)
                    eng.render(page, b, w / pageW[page], 0f, 0f)
                }
            } catch (t: Throwable) {
                b = null
            }
            val r = b
            mainHandler.post { if (!released) done(r) else r?.recycle() }
        }
    }

    /** OCR 인식용 고해상도 쪽 그림 생성(긴 변 최대 maxDim 화소). 호출자가 recycle 처리. */
    fun renderForOcr(page: Int, maxDim: Int = 1600, done: (Bitmap?) -> Unit) {
        val eng = engine ?: return done(null)
        if (released) return done(null)
        executor.execute {
            var b: Bitmap? = null
            try {
                if (!released && page in 0 until eng.pageCount) {
                    val pw = max(1f, pageW[page])
                    val ph = max(1f, pageH[page])
                    val scale = maxDim.toFloat() / max(pw, ph)
                    val w = max(1, (pw * scale).roundToInt())
                    val h = max(1, (ph * scale).roundToInt())
                    b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    b.eraseColor(Color.WHITE)
                    eng.render(page, b, scale, 0f, 0f)
                }
            } catch (t: Throwable) {
                b = null
            }
            val r = b
            mainHandler.post { if (!released) done(r) else r?.recycle() }
        }
    }

    /** 확대 상태 여부 (보이는 화면만 OCR 인식할지 자동 판단용) */
    val isZoomedForOcr: Boolean
        get() = zoom > 1.15f

    /** 현재 화면에 보이는 영역만 고해상도 비트맵으로 렌더링 (확대 시 부분 OCR용) */
    fun renderVisibleForOcr(page: Int, maxDim: Int = 1600, done: (Bitmap?) -> Unit) {
        val eng = engine ?: return done(null)
        if (released || page !in 0 until eng.pageCount || baseTop.size <= page || width <= 0 || height <= 0) {
            return renderForOcr(page, maxDim, done)
        }
        val pw = baseW[page] * zoom
        val ph = baseH[page] * zoom
        val left = (offX() - sx + baseX[page] * zoom).toFloat()
        val top = (baseTop[page] * zoom + offY() - sy).toFloat()
        val visL = max(0f, left)
        val visT = max(0f, top)
        val visR = min(width.toFloat(), left + pw)
        val visB = min(height.toFloat(), top + ph)
        val visW = visR - visL
        val visH = visB - visT
        if (visW < 16f || visH < 16f) {
            return renderForOcr(page, maxDim, done)
        }
        val mul = min(1.5f, maxDim.toFloat() / max(visW, visH))
        val bmpW = max(1, (visW * mul).roundToInt())
        val bmpH = max(1, (visH * mul).roundToInt())
        val renderScale = (pw / max(1f, pageW[page])) * mul
        val ox = (visL - left) * mul
        val oy = (visT - top) * mul

        executor.execute {
            var b: Bitmap? = null
            try {
                if (!released && page in 0 until eng.pageCount) {
                    b = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                    b.eraseColor(Color.WHITE)
                    eng.render(page, b, renderScale, ox, oy)
                }
            } catch (t: Throwable) {
                b = null
            }
            val r = b
            mainHandler.post { if (!released) done(r) else r?.recycle() }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val n = baseTop.size
        if (n == 0 || layoutWidth != width) return
        val stretched = isImage && (stretchX != 1f || stretchY != 1f)
        if (stretched) {
            canvas.save()
            canvas.scale(stretchX, stretchY, width / 2f, height / 2f)
        }
        val zKey = (zoom * 1000f).roundToInt()
        wantedZoomKey = zKey
        val left = (offX() - sx).toFloat() + rubberX
        val oy = offY() - sy
        var first = -1
        var last = -1
        if (slideMode) {
            val r = currentRow.coerceIn(0, rowFirst.size - 1)
            val stops = slideStops(r)
            val stopIdx = currentStop.coerceIn(0, stops.size - 1)
            drawRow(canvas, r, left, oy, zKey).let { first = it.first; last = it.second }
            // 넘기는 중이면 옆 구간(또는 옆 쪽)도 함께 그린다
            if (rubberX < 0f) {
                if (stopIdx + 1 < stops.size) {
                    val nextOy = offY() - stops[stopIdx + 1] * zoom
                    drawRow(canvas, r, left + width + gap, nextOy, zKey)
                } else if (r + 1 < rowFirst.size) {
                    val nextOy = offY() - slideStops(r + 1)[0] * zoom
                    last = drawRow(canvas, r + 1, left + width + gap, nextOy, zKey).second
                }
            } else if (rubberX > 0f) {
                if (stopIdx > 0) {
                    val prevOy = offY() - stops[stopIdx - 1] * zoom
                    drawRow(canvas, r, left - width - gap, prevOy, zKey)
                } else if (r > 0) {
                    val prevStops = slideStops(r - 1)
                    val prevOy = offY() - prevStops[prevStops.size - 1] * zoom
                    first = drawRow(canvas, r - 1, left - width - gap, prevOy, zKey).first
                }
            }
        } else {
            var r = pageRow[pageAt(max(0.0, (sy - offY()) / zoom))]
            while (r < rowFirst.size) {
                if ((rowTop[r] * zoom + oy).toFloat() > height) break
                val fl = drawRow(canvas, r, left, oy, zKey)
                if (fl.first >= 0) {
                    if (first < 0) first = fl.first
                    last = fl.second
                }
                r++
            }
        }
        visFirst = if (first < 0) 0 else first
        visLast = last
        if (aiEnabled && isImage) scheduleAi()
        if (stretched) canvas.restore()
    }

    /** 한 줄(쪽 1~2개)을 그린다. 보인 첫·끝 쪽(없으면 -1) */
    private fun drawRow(canvas: Canvas, r: Int, left: Float, oy: Double, zKey: Int): Pair<Int, Int> {
        val a = rowFirst[r]
        val b = if (r + 1 < rowFirst.size) rowFirst[r + 1] else baseTop.size
        var first = -1
        var last = -1
        for (i in a until b) {
            val top = (baseTop[i] * zoom + oy).toFloat()
            val ph = baseH[i] * zoom
            val pl = left + baseX[i] * zoom
            val pw = baseW[i] * zoom
            if (top > height || top + ph < 0f || pl > width || pl + pw < 0f) continue
            if (first < 0) first = i
            last = i
            drawPage(canvas, i, pl, top, pw, ph, zKey)
        }
        return Pair(first, last)
    }

    // ---------------- AI 선명하게 ----------------

    private var aiLastKey = ""

    /** 화면이 멈추고 0.6초 지나면 보이는 부분을 AI 로 처리한다. */
    private fun scheduleAi() {
        val key = "${(zoom * 1000).roundToInt()}:${sx.roundToInt()}:${sy.roundToInt()}:$width:$height"
        if (key == aiLastKey) return
        aiLastKey = key
        aiGen++
        mainHandler.removeCallbacks(aiRunnable)
        mainHandler.postDelayed(aiRunnable, 600)
    }

    private fun runAi() {
        val img = (engine as? ImageEngine)?.img ?: return
        if (!aiEnabled || released || liveZoom || baseTop.isEmpty()) return
        val pw = baseW[0] * zoom
        val k = pw / pageW[0]                 // 화면 화소 / 그림 화소
        if (k < 1.5f) {
            listener?.onAiStatus(if (aiBitmap == null) "AI: 원본보다 크게 확대하면 작동합니다" else null)
            return
        }
        val left = (offX() - sx + baseX[0] * zoom).toFloat()
        val top = (baseTop[0] * zoom + offY() - sy).toFloat()
        // 보이는 그림 영역(그림 화소 좌표)
        val vx0 = max(0f, -left / k); val vy0 = max(0f, -top / k)
        val vx1 = min(img.width.toFloat(), (width - left) / k)
        val vy1 = min(img.height.toFloat(), (height - top) / k)
        if (vx1 <= vx0 || vy1 <= vy0) return
        if (aiBitmap != null && aiRect.left <= vx0 && aiRect.top <= vy0 && aiRect.right >= vx1 && aiRect.bottom >= vy1) {
            listener?.onAiStatus(null)
            return
        }
        // 조금 넉넉하게(10%) 잡되, 한 번에 처리할 크기는 약 40만 화소까지
        val mx = (vx1 - vx0) * 0.1f; val my = (vy1 - vy0) * 0.1f
        var x0 = max(0f, vx0 - mx); var y0 = max(0f, vy0 - my)
        var x1 = min(img.width.toFloat(), vx1 + mx); var y1 = min(img.height.toFloat(), vy1 + my)
        if ((x1 - x0) * (y1 - y0) > 400_000f) { x0 = vx0; y0 = vy0; x1 = vx1; y1 = vy1 }
        if ((x1 - x0) * (y1 - y0) > 400_000f) {
            listener?.onAiStatus("AI: 조금 더 확대하면 작동합니다")
            return
        }
        val rx0 = x0.toInt(); val ry0 = y0.toInt(); val rx1 = ceil(x1).toInt(); val ry1 = ceil(y1).toInt()
        val gen = aiGen
        val n = SrEngine.patches(rx1 - rx0, ry1 - ry0)
        listener?.onAiStatus("AI 선명하게 처리 중… 0/$n")
        aiExecutor.execute {
            var out: Bitmap? = null
            var err: String? = null
            try {
                val eng = SrEngine.get(context)
                if (eng == null) err = "AI 부품을 불러오지 못했습니다" else {
                    val part = img.decodeRegion(rx0, ry0, rx1, ry1, 1)
                    if (part != null) {
                        out = eng.upscale(part,
                            { d, t -> if (gen == aiGen) mainHandler.post { if (gen == aiGen) listener?.onAiStatus("AI 선명하게 처리 중… $d/$t") } },
                            { gen != aiGen || released })
                        part.recycle()
                    }
                }
            } catch (e: OutOfMemoryError) {
                err = "메모리가 부족해 AI 처리를 못 했습니다"
            } catch (t: Throwable) {
                android.util.Log.e("PdfDocumentView", "AI upscale failed", t)
                err = "AI 처리 중 문제가 생겼습니다 (${t.javaClass.simpleName})"
            }
            val res = out
            mainHandler.post {
                if (gen != aiGen || released || !aiEnabled) {
                    res?.recycle()
                    return@post
                }
                if (res != null) {
                    aiBitmap?.recycle()
                    aiBitmap = res
                    aiRect.set(rx0.toFloat(), ry0.toFloat(), rx1.toFloat(), ry1.toFloat())
                    listener?.onAiStatus(null)
                    invalidate()
                } else listener?.onAiStatus(err)
            }
        }
    }

    private fun drawPage(canvas: Canvas, i: Int, left: Float, top: Float, pw: Float, ph: Float, zKey: Int) {
        dst.set(left, top, left + pw, top + ph)
        canvas.drawRect(dst, pagePaint)
        val thumb = thumbCache.get(i)
        if (thumb != null) {
            canvas.drawBitmap(thumb, null, dst, bmpPaint)
        } else {
            requestThumb(i)
        }

        val visL = max(0f, -left)
        val visR = min(pw, width - left)
        val visT = max(0f, -top)
        val visB = min(ph, height - top)
        if (visR > visL && visB > visT) {
            val tx0 = (visL / TILE).toInt()
            val tx1 = ((visR - 1f) / TILE).toInt()
            val ty0 = (visT / TILE).toInt()
            val ty1 = ((visB - 1f) / TILE).toInt()
            for (ty in ty0..ty1) {
                for (tx in tx0..tx1) {
                    val key = "$i:$zKey:$tx:$ty"
                    val bmp = tileCache.get(key)
                    if (bmp != null) {
                        val x = left + tx * TILE
                        val y = top + ty * TILE
                        dst.set(x, y, x + bmp.width, y + bmp.height)
                        canvas.drawBitmap(bmp, null, dst, bmpPaint)
                    } else if (!liveZoom) {
                        requestTile(i, zKey, tx, ty, pw, ph, key)
                    }
                }
            }
        }
        val ai = aiBitmap
        if (ai != null && isImage) {
            val k = pw / pageW[i]
            dst.set(left + aiRect.left * k, top + aiRect.top * k, left + aiRect.right * k, top + aiRect.bottom * k)
            canvas.drawBitmap(ai, null, dst, bmpPaint)
        }
        drawAnnots(canvas, i, left, top, pw / pageW[i])
        if (hits.isNotEmpty()) {
            val k = pw / pageW[i]
            for ((idx, h) in hits.withIndex()) {
                if (h.page != i) continue
                dst.set(left + h.rect.left * k, top + h.rect.top * k, left + h.rect.right * k, top + h.rect.bottom * k)
                canvas.drawRect(dst, if (idx == hitIndex) hitNowPaint else hitPaint)
            }
        }
        dst.set(left, top, left + pw, top + ph)
        canvas.drawRect(dst, borderPaint)
    }

    // ---------------- 찾기 ----------------

    /** PDF 안에서 글자를 찾아 위치 목록을 돌려준다. 이 휴대폰·문서에서 못 하면 null. */
    fun search(query: String, done: (List<Hit>?) -> Unit) {
        val eng = engine
        if (released || query.isBlank() || eng == null || !eng.supportsText) {
            done(null)
            return
        }
        executor.execute {
            val res = try {
                eng.search(query) { released }
            } catch (t: Throwable) {
                null
            }
            mainHandler.post { if (!released) done(res) }
        }
    }

    fun setHits(list: List<Hit>) {
        hits = list
        hitIndex = -1
        invalidate()
    }

    /** n 번째 찾은 곳으로 화면을 옮긴다. */
    fun showHit(n: Int) {
        if (n !in hits.indices || baseTop.isEmpty()) return
        hitIndex = n
        val h = hits[n]
        val p = h.page.coerceIn(0, baseTop.size - 1)
        if (slideMode) {
            if (pageRow[p] != currentRow) goToPage(p)
            invalidate()
            return
        }
        val bs = baseW[p] / pageW[p]
        scroller.forceFinished(true)
        sy = (baseTop[p] + h.rect.centerY() * bs) * zoom - height / 2.0
        sx = (baseX[p] + h.rect.centerX() * bs) * zoom - width / 2.0
        clampScroll()
        updateCurrentPage(true)
        invalidate()
    }

    // ---------------- 백그라운드 그리기 ----------------

    private fun requestThumb(page: Int) {
        if (released || !pendingThumbs.add(page)) return
        val tw = max(240, width / 3)
        executor.execute {
            var result: Bitmap? = null
            try {
                val eng = engine
                if (!released && eng != null && page >= visFirst - 2 && page <= visLast + 2) {
                    val th = max(1, (tw * pageH[page] / pageW[page]).toInt())
                    val b = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                    b.eraseColor(Color.WHITE)
                    eng.render(page, b, tw / pageW[page], 0f, 0f)
                    result = b
                }
            } catch (t: Throwable) {
                result = null
            }
            val done = result
            mainHandler.post {
                pendingThumbs.remove(page)
                if (done != null && !released) {
                    thumbCache.put(page, done)
                    invalidate()
                }
            }
        }
    }

    private fun requestTile(page: Int, zKey: Int, tx: Int, ty: Int, pw: Float, ph: Float, key: String) {
        if (released || !pendingTiles.add(key)) return
        executor.execute {
            var result: Bitmap? = null
            try {
                val eng = engine
                if (!released && eng != null && zKey == wantedZoomKey &&
                    page >= visFirst - 2 && page <= visLast + 2
                ) {
                    val bw = ceil(min(TILE.toFloat(), pw - tx * TILE)).toInt()
                    val bh = ceil(min(TILE.toFloat(), ph - ty * TILE)).toInt()
                    if (bw > 0 && bh > 0) {
                        val b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                        b.eraseColor(Color.WHITE)
                        eng.render(page, b, pw / pageW[page], tx * TILE.toFloat(), ty * TILE.toFloat())
                        result = b
                    }
                }
            } catch (t: Throwable) {
                result = null
            }
            val done = result
            mainHandler.post {
                pendingTiles.remove(key)
                if (done != null && !released) {
                    tileCache.put(key, done)
                    invalidate()
                }
            }
        }
    }
}
