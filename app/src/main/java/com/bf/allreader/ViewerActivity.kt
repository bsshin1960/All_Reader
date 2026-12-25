package com.bf.allreader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.net.Uri
import android.os.Build
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.os.Bundle
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.KeyEvent
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.bf.allreader.doc.DocException
import com.bf.allreader.doc.DocumentConverter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import kotlin.math.max

class ViewerActivity : AppCompatActivity(), PdfDocumentView.Listener, TtsReader.Listener {

    companion object {
        const val EXTRA_PATH = "path"

        private val MIME_EXT = mapOf(
            "application/pdf" to "pdf",
            "application/msword" to "doc",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
            "application/vnd.ms-excel" to "xls",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
            "application/vnd.ms-powerpoint" to "ppt",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
            "application/x-hwp" to "hwp",
            "application/haansofthwp" to "hwp",
            "application/vnd.hancom.hwp" to "hwp",
            "application/hwp+zip" to "hwpx",
            "application/vnd.hancom.hwpx" to "hwpx",
            "image/jpeg" to "jpg",
            "image/png" to "png",
            "image/gif" to "gif",
            "image/bmp" to "bmp",
            "image/webp" to "webp",
            "text/plain" to "txt"
        )
    }

    private lateinit var pdfView: PdfDocumentView
    private lateinit var pagePill: TextView
    private lateinit var zoomPill: TextView
    private lateinit var loadingBox: View
    private lateinit var loadingText: TextView
    private lateinit var toolbar: MaterialToolbar
    private lateinit var topBar: View
    private lateinit var bottomBar: View
    private lateinit var bottomLine: View
    private lateinit var root: View

    private var fullScreen = false
    private var fullHintShown = false
    private var imageHasText: Boolean? = null
    /** Word·Excel·PPT·HWP·TXT 를 바꿀 때 저장한 쪽별 글자 파일 */
    @Volatile private var pageTextFile: File? = null
    private var pageTexts: List<String>? = null
    /** 쪽별 OCR 인식 결과 캐시(빈 문자열 = 인식 시도했으나 글자 없음) */
    private val ocrCache = HashMap<Int, String>()

    private var zoomSheet: ZoomSheet? = null
    private var docName = ""
    private var docSize = -1L
    private var pageTotal = 0
    private var format: DocFormat? = null

    // v1.3: 공유·인쇄·북마크·찾기
    private var origFile: File? = null     // 휴대폰 안의 원본 파일(경로로 연 경우)
    private var origUri: Uri? = null       // 다른 앱에서 받은 파일
    @Volatile private var shownPdf: File? = null  // 화면에 보이는 PDF 파일(변환본 포함)
    private var docKey = ""
    private lateinit var searchBar: View
    private lateinit var searchInput: EditText
    private lateinit var searchCount: TextView
    private var hitTexts: List<Int> = emptyList()   // 안드로이드 15 미만: 글자가 있는 쪽 목록
    private var hitCount = 0
    private var hitNow = -1
    private var posHits = false

    private val hideZoomPill = Runnable {
        zoomPill.animate().alpha(0f).setDuration(250).start()
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(Ui.wrapFontScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.applyTheme(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_viewer)
        Ui.setupEdges(this, findViewById(R.id.root), findViewById(R.id.topBar), findViewById(R.id.bottomBar))

        pdfView = findViewById(R.id.pdfView)
        pagePill = findViewById(R.id.pagePill)
        zoomPill = findViewById(R.id.zoomPill)
        loadingBox = findViewById(R.id.loadingBox)
        loadingText = findViewById(R.id.loadingText)
        toolbar = findViewById(R.id.toolbar)
        topBar = findViewById(R.id.topBar)
        bottomBar = findViewById(R.id.bottomBar)
        bottomLine = findViewById(R.id.bottomLine)
        root = findViewById(R.id.root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (findViewById<View>(R.id.textModeBox).visibility == View.VISIBLE) closeTextMode()
                else if (pdfView.annotTool != 0) setAnnotMode(false)
                else if (searchBar.visibility == View.VISIBLE) closeSearch()
                else finish()
            }
        })

        toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        toolbar.inflateMenu(R.menu.viewer_menu)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_search -> openSearch()
                R.id.action_goto -> askPage()
                R.id.action_toc -> showToc()
                R.id.action_annot -> setAnnotMode(true)
                R.id.action_thumbs -> showThumbs()
                R.id.action_slide -> toggleSlide()
                R.id.action_spread -> toggleSpread()
                R.id.action_bookmarks -> showBookmarks()
                R.id.action_rotate -> rotateScreen()
                R.id.action_lock -> toggleZoomLock()
                R.id.action_print -> printDoc()
                R.id.action_share -> shareDoc()
                R.id.action_info -> showInfo()
            }
            true
        }

        findViewById<View>(R.id.btnZoom).setOnClickListener { openZoomSheet() }
        findViewById<View>(R.id.btnSlide).setOnClickListener { toggleSlide() }
        findViewById<View>(R.id.btnNight).setOnClickListener { toggleNight() }
        findViewById<View>(R.id.btnBookmark).setOnClickListener { showBookmarks() }
        findViewById<View>(R.id.btnTts).setOnClickListener { toggleTts() }
        findViewById<View>(R.id.btnText).setOnClickListener { openTextMode() }
        setupV17()

        searchBar = findViewById(R.id.searchBar)
        searchInput = findViewById(R.id.searchInput)
        searchCount = findViewById(R.id.searchCount)
        searchInput.setOnEditorActionListener { _, id, ev ->
            if (id == EditorInfo.IME_ACTION_SEARCH || ev?.keyCode == KeyEvent.KEYCODE_ENTER) {
                runSearch(); true
            } else false
        }
        findViewById<View>(R.id.searchNext).setOnClickListener { stepHit(1) }
        findViewById<View>(R.id.searchPrev).setOnClickListener { stepHit(-1) }
        findViewById<View>(R.id.searchClose).setOnClickListener { closeSearch() }

        if (Prefs.keepOn(this)) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        pdfView.night = Prefs.night(this)
        pdfView.zoomLocked = Prefs.lockDefault(this)
        tintButton(R.id.btnNight, pdfView.night)
        applyCompact()
        pagePill.setOnClickListener { askPage() }

        pdfView.fullDisplay = Prefs.fullDisplay(this)
        pdfView.freeStretch = Prefs.freeStretch(this)
        pdfView.listener = this
        setFullScreen(Prefs.fullDisplay(this))
        loadDocument()
    }

    override fun onPause() {
        super.onPause()
        if (pageTotal > 0 && docKey.isNotEmpty()) Prefs.saveLastPos(this, docKey, pdfView.currentPage, pdfView.zoom)
    }

    override fun onDestroy() {
        tts?.shutdown()
        tts = null
        ocrCache.clear()
        pagePill.removeCallbacks(hideZoomPill)
        pdfView.release()
        super.onDestroy()
    }

    private class Source(val name: String, val ext: String, val recentId: String?, val fd: ParcelFileDescriptor?, val file: File?)

    private fun loadDocument() {
        val repo = FileRepository(this)
        Thread {
            try {
                val src = openSource()
                val fmt = DocFormat.fromName("x.${src.ext}")
                format = fmt
                runOnUiThread {
                    docName = src.name
                    docKey = src.recentId ?: "${src.name}|$docSize"
                    toolbar.title = src.name
                    src.recentId?.let { repo.addRecent(it, src.name) }
                    if (fmt != null && fmt != DocFormat.PDF) loadingText.text =
                        if (fmt == DocFormat.IMG) "그림을 여는 중…" else "${fmt.label} 문서를 여는 중…"
                }
                if (fmt == DocFormat.IMG) OldPhone.imageProblem(src.ext)?.let { msg ->
                    runOnUiThread { onError(msg) }
                    return@Thread
                }
                if (src.file != null) {
                    NavPlaylist.ensureFolderFallback(src.file, mediaOnly = false)
                }
                if (fmt == DocFormat.IMG && src.file != null) {
                    val f = src.file
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        pdfView.openImage(f)
                    }
                    return@Thread
                }
                val fd: ParcelFileDescriptor = src.fd ?: run {
                    val f = src.file ?: throw IOException("파일을 읽을 수 없습니다.")
                    if (fmt == null || fmt == DocFormat.PDF) {
                        shownPdf = f
                        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
                    } else {
                        val pdf = DocumentConverter.convert(this, f, src.ext, src.recentId ?: f.absolutePath)
                        pageTextFile = DocumentConverter.textFileFor(pdf)
                        docOutline = DocumentConverter.outlineFor(pdf)
                        shownPdf = pdf
                        ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)
                    }
                }
                // 열 때마다 새 손잡이를 주는 함수(암호 다시 넣기·엔진 바꾸기에 씀)
                var firstFd: ParcelFileDescriptor? = fd
                val reopenFile = shownPdf
                val reopenUri = origUri
                val opener: () -> ParcelFileDescriptor = {
                    firstFd?.also { firstFd = null }
                        ?: reopenFile?.let { ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
                        ?: reopenUri?.let { contentResolver.openFileDescriptor(it, "r") }
                        ?: throw IOException("파일을 다시 열 수 없습니다.")
                }
                pdfOpener = opener
                runOnUiThread { if (!isDestroyed) pdfView.open(opener) else fd.close() }
            } catch (e: DocException) {
                runOnUiThread { onError(e.message ?: "문서를 열 수 없습니다.") }
            } catch (e: OutOfMemoryError) {
                runOnUiThread { onError("문서가 너무 커서 열 수 없습니다.") }
            } catch (e: Throwable) {
                runOnUiThread { onError("문서를 열 수 없습니다.\n파일이 손상되었거나 지원하지 않는 내용이 있을 수 있습니다.") }
            }
        }.start()
    }

    private fun openSource(): Source {
        val path = intent.getStringExtra(EXTRA_PATH)
        if (path != null) {
            val f = File(path)
            docSize = f.length()
            origFile = f
            return Source(f.name, f.extension.lowercase(Locale.ROOT), path, null, f)
        }
        val uri: Uri = intent.data ?: throw IOException("열 파일이 지정되지 않았습니다.")
        if (uri.scheme == "file") {
            val f = File(uri.path ?: "")
            docSize = f.length()
            origFile = f
            return Source(f.name, f.extension.lowercase(Locale.ROOT), f.absolutePath, null, f)
        }
        origUri = uri
        var name = queryName(uri) ?: "문서"
        var ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (DocFormat.fromName(name) == null) {
            val mime = intent.type ?: contentResolver.getType(uri)
            val guess = MIME_EXT[mime] ?: "pdf"
            ext = guess
            if (!name.lowercase(Locale.ROOT).endsWith(".$guess")) name = "$name.$guess"
        }
        val persisted = contentResolver.persistedUriPermissions.any { it.uri == uri }
        val recentId = if (persisted) uri.toString() else null
        if (ext == "pdf") {
            var fd: ParcelFileDescriptor? = try {
                contentResolver.openFileDescriptor(uri, "r")
            } catch (e: Exception) {
                null
            }
            if (fd != null && fd.statSize <= 0L) {
                fd.close()
                fd = null
            }
            if (fd != null) {
                docSize = fd.statSize
                return Source(name, ext, recentId, fd, null)
            }
        }
        val tmp = File(cacheDir, "opened.$ext")
        val input = contentResolver.openInputStream(uri) ?: throw IOException("파일을 읽을 수 없습니다.")
        input.use { ins -> FileOutputStream(tmp).use { out -> ins.copyTo(out) } }
        docSize = tmp.length()
        return Source(name, ext, recentId, null, tmp)
    }

    private fun queryName(uri: Uri): String? =
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (e: Exception) {
            null
        }

    private fun openZoomSheet() {
        val sheet = zoomSheet ?: ZoomSheet(this, pdfView).also { zoomSheet = it }
        sheet.update(pdfView.zoom)
        sheet.show()
    }

    private fun askPage() {
        if (pageTotal <= 0) return
        val input = EditText(this)
        input.inputType = InputType.TYPE_CLASS_NUMBER
        input.hint = "1 ~ $pageTotal"
        input.setText((pdfView.currentPage + 1).toString())
        input.selectAll()
        val pad = (20 * resources.displayMetrics.density).toInt()
        input.setPadding(pad, pad / 2, pad, pad / 2)
        AlertDialog.Builder(this)
            .setTitle("쪽 이동 (1 ~ $pageTotal)")
            .setView(input)
            .setPositiveButton("이동") { _, _ ->
                val n = input.text.toString().toIntOrNull()
                if (n != null) pdfView.goToPage(n - 1)
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showInfo() {
        val size = when {
            docSize >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", docSize / 1048576.0)
            docSize >= 0L -> String.format(Locale.US, "%d KB", docSize / 1024L)
            else -> "알 수 없음"
        }
        val kind = format?.label ?: "PDF"
        val marks = if (docKey.isEmpty()) 0 else Prefs.bookmarks(this, docKey).size
        AlertDialog.Builder(this)
            .setTitle("문서 정보")
            .setMessage(
                "파일 이름: $docName\n형식: $kind\n전체 쪽 수: $pageTotal\n파일 크기: $size\n현재 배율: ${Math.round(pdfView.zoom * 100)}%\n북마크: ${marks}개"
            )
            .setPositiveButton("확인", null)
            .show()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyCompact()
        applySpread()
        // 가로 ↔ 세로 회전 시 설정(전체화면/일반화면)에 맞춰 항상 기본 상태로 초기화
        val fd = Prefs.fullDisplay(this)
        pdfView.fullDisplay = fd
        pdfView.freeStretch = Prefs.freeStretch(this)
        setFullScreen(fd)
        pdfView.post { pdfView.resetZoomToFullWidth() }
    }

    /**
     * 메뉴 공간 줄이기: 위 막대 48dp, 아래 도구 막대는 세로 화면에서 아이콘+작은 글씨,
     * 가로 화면(높이가 낮음)에서는 위 막대 40dp·아래 막대 아이콘만(약 36dp).
     */
    private fun applyCompact() {
        val d = resources.displayMetrics.density
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        toolbar.layoutParams.height = ((if (land) 40 else 48) * d).toInt()
        toolbar.requestLayout()
        val bar = bottomBar as ViewGroup
        for (i in 0 until bar.childCount) {
            val item = bar.getChildAt(i) as? ViewGroup ?: continue
            item.setPadding(0, ((if (land) 6 else 4) * d).toInt(), 0, ((if (land) 6 else 3) * d).toInt())
            (item.getChildAt(0) as? ImageView)?.layoutParams?.let { lp ->
                lp.width = ((if (land) 22 else 22) * d).toInt(); lp.height = lp.width
            }
            (item.getChildAt(1) as? TextView)?.let { tv ->
                tv.visibility = if (land) View.GONE else View.VISIBLE
                tv.textSize = 11f
            }
            item.requestLayout()
        }
    }

    // ---------- v1.3 편의 기능 ----------

    private fun tintButton(id: Int, on: Boolean) {
        val g = findViewById<ViewGroup>(id)
        val c = if (on) 0xFFFFB300.toInt() else Ui.primary(this)
        (g.getChildAt(0) as? ImageView)?.setColorFilter(c)
        (g.getChildAt(1) as? TextView)?.setTextColor(c)
    }

    /** 이미지에 의미 있는 글자(10자 이상)가 포함되어 있는지 오프라인 OCR로 판별(결과 캐시) */
    private fun checkImageHasText(done: (Boolean) -> Unit) {
        imageHasText?.let { done(it); return }
        ocrCache[0]?.let { cached ->
            val has = cached.count { it.isLetterOrDigit() } >= 10
            imageHasText = has
            done(has)
            return
        }
        pdfView.renderForOcr(0) { bmp ->
            if (bmp == null || isDestroyed) {
                done(false)
                return@renderForOcr
            }
            OcrEngine.recognize(bmp) { ocrText ->
                if (isDestroyed) return@recognize
                val text = ocrText ?: ""
                ocrCache[0] = text
                val has = text.count { it.isLetterOrDigit() } >= 10
                imageHasText = has
                done(has)
            }
        }
    }

    private fun toggleNight() {
        val next = !pdfView.night
        Prefs.setNight(this, next)
        tintButton(R.id.btnNight, next)
        applyCompact()
        if (!next) {
            pdfView.nightInvert = true
            pdfView.night = false
            Ui.toast(this, "야간 모드를 껐습니다.")
            return
        }
        if (!pdfView.isImage) {
            pdfView.nightInvert = true
            pdfView.night = true
            Ui.toast(this, "야간 모드를 켰습니다.")
            return
        }
        // 이미지 파일: 글자가 있는 이미지만 반전하고, 인물·풍경 사진은 원본 색상 유지
        pdfView.nightInvert = false
        pdfView.night = true
        checkImageHasText { hasText ->
            if (isDestroyed || !pdfView.night) return@checkImageHasText
            pdfView.nightInvert = hasText
            Ui.toast(
                this,
                if (hasText) "야간 모드를 켰습니다."
                else "인물·풍경 사진은 원본 색상을 유지합니다."
            )
        }
    }

    fun toggleZoomLock() {
        pdfView.zoomLocked = !pdfView.zoomLocked
        toolbar.menu.findItem(R.id.action_lock)?.isChecked = pdfView.zoomLocked
        Ui.toast(this, if (pdfView.zoomLocked) "확대 고정: 두 손가락으로 확대·축소가 되지 않습니다." else "확대 고정을 풀었습니다.")
    }

    val zoomLocked: Boolean get() = pdfView.zoomLocked

    fun rotateScreen() {
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        requestedOrientation = if (land) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        Ui.toast(this, if (land) "세로 화면으로 돌렸습니다." else "가로 화면으로 돌렸습니다.")
    }

    fun printDoc() {
        if (pageTotal <= 0) return
        val pdf = shownPdf
        if (pdf != null) {
            DocShare.print(this, pdf, docName, pageTotal)
            return
        }
        // 다른 앱에서 받은 PDF: 임시 사본을 만들어 인쇄
        val uri = origUri ?: return
        Thread {
            val f = File(cacheDir, "print.pdf")
            val ok = try {
                contentResolver.openInputStream(uri)?.use { ins -> FileOutputStream(f).use { ins.copyTo(it) } } != null
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                if (ok) {
                    shownPdf = f
                    DocShare.print(this, f, docName, pageTotal)
                } else Ui.toast(this, "인쇄할 파일을 준비하지 못했습니다.")
            }
        }.start()
    }

    fun shareDoc() {
        DocShare.share(this, origFile, origUri, docName)
    }

    // 북마크
    private fun showBookmarks() {
        if (pageTotal <= 0 || docKey.isEmpty()) return
        val marks = Prefs.bookmarks(this, docKey)
        val cur = pdfView.currentPage
        val has = marks.contains(cur)
        val items = ArrayList<String>()
        items.add(if (has) "☆ 이 쪽(${cur + 1}쪽) 북마크 지우기" else "★ 이 쪽(${cur + 1}쪽) 북마크 하기")
        for (p in marks) items.add("${p + 1}쪽으로 가기")
        AlertDialog.Builder(this)
            .setTitle(if (marks.isEmpty()) "북마크 (아직 없음)" else "북마크 ${marks.size}개")
            .setItems(items.toTypedArray()) { _, which ->
                if (which == 0) {
                    if (has) marks.remove(cur) else marks.add(cur)
                    Prefs.setBookmarks(this, docKey, marks)
                    updatePill(cur)
                    Ui.toast(this, if (has) "북마크를 지웠습니다." else "${cur + 1}쪽을 북마크했습니다.")
                } else {
                    pdfView.goToPage(marks[which - 1])
                }
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    // 문서 안 찾기
    private fun openSearch() {
        if (pageTotal <= 0) return
        if (format == DocFormat.IMG) {
            Ui.toast(this, "그림 파일에는 찾을 글자가 없습니다.")
            return
        }
        if (pageTextFile == null && Build.VERSION.SDK_INT < 35) {
            Ui.toast(this, "PDF 안 찾기는 안드로이드 15 이상에서 됩니다.")
            return
        }
        searchBar.visibility = View.VISIBLE
        searchInput.requestFocus()
        val im = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        im.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun closeSearch() {
        searchBar.visibility = View.GONE
        pdfView.setHits(emptyList())
        hitCount = 0
        val im = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        im.hideSoftInputFromWindow(searchInput.windowToken, 0)
    }

    private fun runSearch() {
        val q = searchInput.text.toString().trim()
        if (q.isEmpty()) return
        val im = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        im.hideSoftInputFromWindow(searchInput.windowToken, 0)
        searchCount.text = "찾는 중"
        if (pdfView.supportsText) {
            pdfView.search(q) { list ->
                if (list != null && (list.isNotEmpty() || pageTextFile == null)) {
                    posHits = true
                    pdfView.setHits(list)
                    showResult(list.size)
                } else searchByText(q)
            }
        } else searchByText(q)
    }

    /** 위치를 모를 때: 글자가 들어 있는 쪽만 찾아 그 쪽으로 간다. */
    private fun searchByText(q: String) {
        posHits = false
        pdfView.setHits(emptyList())
        val texts = pageTexts ?: try {
            pageTextFile?.readText(Charsets.UTF_8)?.split(DocumentConverter.PAGE_SEP)?.also { pageTexts = it }
        } catch (e: Exception) {
            null
        }
        if (texts == null) {
            hitTexts = emptyList(); hitCount = 0
            searchCount.text = "-"
            Ui.toast(this, "이 휴대폰(안드로이드 ${Build.VERSION.RELEASE})에서는 이 문서의 글자 찾기를 할 수 없습니다.")
            return
        }
        val pages = ArrayList<Int>()
        texts.forEachIndexed { i, t -> if (t.contains(q, ignoreCase = true)) pages.add(i) }
        hitTexts = pages
        showResult(pages.size)
    }

    private fun showResult(n: Int) {
        hitCount = n
        hitNow = -1
        if (n == 0) {
            searchCount.text = "0개"
            Ui.toast(this, "찾는 글자가 없습니다.")
            return
        }
        stepHit(1)
    }

    private fun stepHit(d: Int) {
        if (hitCount <= 0) return
        hitNow = ((hitNow + d) % hitCount + hitCount) % hitCount
        if (posHits) {
            pdfView.showHit(hitNow)
            searchCount.text = "${hitNow + 1}/$hitCount"
        } else {
            pdfView.goToPage(hitTexts[hitNow])
            searchCount.text = "${hitNow + 1}/${hitCount}쪽"
        }
    }

    // ---------- 전체 화면 ----------

    private fun setFullScreen(on: Boolean) {
        fullScreen = on
        val v = if (on) View.GONE else View.VISIBLE
        topBar.visibility = v
        bottomBar.visibility = v
        bottomLine.visibility = v
        val c = WindowInsetsControllerCompat(window, root)
        if (on) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
            if (!fullHintShown) {
                fullHintShown = true
                Ui.toast(this, "전체 화면입니다. 다시 두 번 누르면 돌아갑니다.")
            }
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // ---------- 글자 복사 ----------

    private fun copyPage(page: Int) {
        val visibleOnly = pdfView.isZoomedForOcr && page == pdfView.currentPage
        Ui.toast(this, if (visibleOnly) "화면에 보이는 영역 글자 인식 중(OCR)..." else "${page + 1}쪽 글자를 불러오는 중...")
        pageTextOf(page, preferVisible = visibleOnly) { showCopyDialog(page, it) }
    }

    private fun showCopyDialog(page: Int, text: String?) {
        if (isFinishing || isDestroyed) return
        val t = text?.trim()
        if (t.isNullOrEmpty()) {
            Ui.toast(this, "이 쪽에는 복사할 글자가 없습니다. (그림으로 된 쪽일 수 있습니다)")
            return
        }
        val d = resources.displayMetrics.density
        val tv = TextView(this)
        tv.text = t
        tv.textSize = 16f
        tv.setTextColor(0xFF1F2430.toInt())
        tv.setTextIsSelectable(true)
        tv.setLineSpacing(0f, 1.2f)
        val pad = (20 * d).toInt()
        tv.setPadding(pad, (4 * d).toInt(), pad, pad)
        val scroll = ScrollView(this)
        scroll.addView(tv, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val hint = TextView(this)
        hint.text = "글자를 길게 누르면 원하는 부분만 골라 복사할 수 있습니다."
        hint.textSize = 13f
        hint.setTextColor(0xFF6B7385.toInt())
        hint.setPadding(pad, (8 * d).toInt(), pad, (6 * d).toInt())
        val box = android.widget.LinearLayout(this)
        box.orientation = android.widget.LinearLayout.VERTICAL
        box.addView(hint)
        box.addView(scroll, android.widget.LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, (resources.displayMetrics.heightPixels * 0.5f).toInt()))
        AlertDialog.Builder(this)
            .setTitle("${page + 1}쪽 글자 복사")
            .setView(box)
            .setPositiveButton("전체 복사") { _, _ -> copyToClipboard(t) }
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(docName, text))
        // 안드로이드 13 이상은 시스템이 복사 알림을 직접 보여 준다.
        if (Build.VERSION.SDK_INT < 33) Ui.toast(this, "복사했습니다. 다른 앱에서 붙여 넣기 하세요.")
    }

    // ---------- PdfDocumentView.Listener ----------

    override fun onFileSlide(dir: Int): Boolean {
        val curId = intent.getStringExtra(EXTRA_PATH) ?: intent.data?.toString()
        val idx = NavPlaylist.syncIndex(curId)
        if (idx < 0 || NavPlaylist.items.size <= 1) {
            Ui.toast(this, "목록에 다른 파일이 없습니다.")
            return false
        }
        val next = idx + dir
        if (next !in NavPlaylist.items.indices) {
            Ui.toast(this, if (dir > 0) "마지막 파일입니다." else "첫 번째 파일입니다.")
            return false
        }
        val nextDoc = NavPlaylist.items[next]
        NavPlaylist.index = next
        // 이미지 → 이미지 연속 전환은 액티비티 재시작 없이 즉시 교체
        if (pdfView.isImage && !nextDoc.isUri && nextDoc.format == DocFormat.IMG) {
            val nextFile = File(nextDoc.id)
            if (nextFile.exists()) {
                intent.putExtra(EXTRA_PATH, nextFile.absolutePath)
                docName = nextFile.name
                docSize = nextFile.length()
                docKey = "${nextFile.absolutePath}|$docSize"
                toolbar.title = docName
                imageHasText = null
                ocrCache.clear()
                pdfView.openImage(nextFile)
                return true
            }
        }
        val isMedia = nextDoc.format?.isMedia == true
        val target = if (isMedia) MediaPlayerActivity::class.java else ViewerActivity::class.java
        val i = Intent(this, target)
        if (nextDoc.isUri) {
            i.data = Uri.parse(nextDoc.id)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            i.putExtra(if (isMedia) MediaPlayerActivity.EXTRA_PATH else EXTRA_PATH, nextDoc.id)
        }
        startActivity(i)
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
        finish()
        return true
    }

    override fun onAiStatus(msg: String?) {
        val pill = findViewById<TextView>(R.id.aiPill)
        if (msg == null) pill.visibility = View.GONE else {
            pill.text = msg
            pill.visibility = View.VISIBLE
        }
    }

    override fun onDoubleTap() {
        setFullScreen(!fullScreen)
    }

    override fun onLongPress(page: Int) {
        if (pageTotal > 0) copyPage(page)
    }

    // ---------- v1.7 글자 모드·큰 글씨 / 읽어 주기 / 형광펜·펜·메모 ----------

    /** 쪽 글 가져오기: 이미지/확대 시 화면 영역 OCR 우선, 기본 문서는 문서 글자 → 변환 글자 → 전체 OCR */
    private fun pageTextOf(page: Int, preferVisible: Boolean = false, done: (String?) -> Unit) {
        if (preferVisible && (pdfView.isZoomedForOcr || pdfView.isImage) && page == pdfView.currentPage) {
            if (findViewById<View>(R.id.ttsBar).visibility == View.VISIBLE) {
                findViewById<TextView>(R.id.ttsInfo).text = "화면 영역 글자 인식 중(OCR)..."
            }
            pdfView.renderVisibleForOcr(page) { bmp ->
                if (bmp == null || isDestroyed) {
                    done(null)
                    return@renderVisibleForOcr
                }
                OcrEngine.recognize(bmp) { ocrText ->
                    if (isDestroyed) return@recognize
                    done(ocrText)
                }
            }
            return
        }
        pdfView.extractText(page) { t ->
            if (!t.isNullOrBlank()) { done(t); return@extractText }
            val texts = pageTexts ?: try {
                pageTextFile?.readText(Charsets.UTF_8)?.split(DocumentConverter.PAGE_SEP)?.also { pageTexts = it }
            } catch (e: Exception) {
                null
            }
            val saved = texts?.getOrNull(page)
            if (!saved.isNullOrBlank()) { done(saved); return@extractText }

            if (ocrCache.containsKey(page)) {
                done(ocrCache[page]?.ifBlank { null })
                return@extractText
            }
            if (findViewById<View>(R.id.ttsBar).visibility == View.VISIBLE) {
                findViewById<TextView>(R.id.ttsInfo).text = "${page + 1}쪽 이미지 글자 인식 중(OCR)..."
            }
            pdfView.renderForOcr(page) { bmp ->
                if (bmp == null || isDestroyed) {
                    done(null)
                    return@renderForOcr
                }
                OcrEngine.recognize(bmp) { ocrText ->
                    if (isDestroyed) return@recognize
                    ocrCache[page] = ocrText ?: ""
                    done(ocrText)
                }
            }
        }
    }

    private var tmPageNo = 0
    private var tmVisibleOnly = false
    private var tmLoadedText: String? = null

    private fun setupV17() {
        findViewById<View>(R.id.tmClose).setOnClickListener { closeTextMode() }
        findViewById<View>(R.id.tmPrev).setOnClickListener { if (tmPageNo > 0) showTextPage(tmPageNo - 1) }
        findViewById<View>(R.id.tmNext).setOnClickListener { if (tmPageNo + 1 < pageTotal) showTextPage(tmPageNo + 1) }
        findViewById<View>(R.id.tmSmaller).setOnClickListener { changeTextSize(-2f) }
        findViewById<View>(R.id.tmBigger).setOnClickListener { changeTextSize(2f) }
        findViewById<View>(R.id.ttsPlay).setOnClickListener {
            val r = tts ?: return@setOnClickListener
            if (r.playing) r.pause() else r.resume()
        }
        findViewById<View>(R.id.ttsStop).setOnClickListener { stopTts() }
        findViewById<View>(R.id.ttsSpeed).setOnClickListener {
            val list = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
            val cur = Prefs.ttsSpeed(this)
            val next = list.firstOrNull { it > cur + 0.01f } ?: list[0]
            Prefs.setTtsSpeed(this, next)
            tts?.speed = next
            updateSpeedLabel()
        }
        updateSpeedLabel()
        buildAnnotBar()
    }

    // ---- 글자 모드 ----

    private fun openTextMode() {
        if (pageTotal == 0) return
        val box = findViewById<View>(R.id.textModeBox)
        box.visibility = View.VISIBLE
        val night = pdfView.night
        box.setBackgroundColor(if (night) 0xFF121212.toInt() else getColor(R.color.surface))
        findViewById<TextView>(R.id.tmText).setTextColor(if (night) 0xFFE0E0E0.toInt() else getColor(R.color.text_main))
        findViewById<TextView>(R.id.tmText).textSize = Prefs.textSize(this)
        tintButton(R.id.btnText, true)
        showTextPage(pdfView.currentPage, preferVisible = pdfView.isZoomedForOcr)
    }

    private fun closeTextMode() {
        findViewById<View>(R.id.textModeBox).visibility = View.GONE
        tintButton(R.id.btnText, false)
        if (tmPageNo != pdfView.currentPage) pdfView.goToPage(tmPageNo)
    }

    private fun showTextPage(p: Int, preferVisible: Boolean = false) {
        tmPageNo = p.coerceIn(0, max(0, pageTotal - 1))
        val tv = findViewById<TextView>(R.id.tmText)
        val visibleOnly = (preferVisible || pdfView.isImage) && pdfView.isZoomedForOcr && tmPageNo == pdfView.currentPage
        tmVisibleOnly = visibleOnly
        tmLoadedText = null
        findViewById<TextView>(R.id.tmPage).text = if (visibleOnly) "${tmPageNo + 1} / $pageTotal 쪽 (화면 영역)" else "${tmPageNo + 1} / $pageTotal 쪽"
        tv.text = when {
            visibleOnly -> "화면 영역 글자 인식 중(OCR)…"
            pdfView.isImage -> "이미지 글자 인식 중(OCR)…"
            else -> "글을 읽어 오는 중…"
        }
        val want = tmPageNo
        pageTextOf(want, preferVisible = visibleOnly || pdfView.isImage) { t ->
            if (want != tmPageNo || isDestroyed) return@pageTextOf
            tmLoadedText = t
            tv.text = if (t.isNullOrBlank()) "이 영역에는 읽을 수 있는 글자가 없습니다."
            else tidy(t)
            findViewById<ScrollView>(R.id.tmScroll).scrollTo(0, 0)
        }
    }

    /** PDF 줄바꿈을 문단 단위로 정리 */
    private fun tidy(t: String): String {
        val lines = t.replace("\r", "").split('\n')
        val sb = StringBuilder()
        for ((i, raw) in lines.withIndex()) {
            val l = raw.trimEnd()
            if (l.isBlank()) { if (!sb.endsWith("\n\n")) sb.append("\n\n"); continue }
            sb.append(l.trimStart())
            val next = lines.getOrNull(i + 1)?.trim() ?: ""
            val end = l.lastOrNull() ?: ' '
            if (end in ".?!:。" || next.isEmpty() || next.startsWith("•") || next.startsWith("-") || l.length < 25) sb.append('\n')
            else sb.append(' ')
        }
        return sb.toString().trim()
    }

    private fun changeTextSize(d: Float) {
        val v = (Prefs.textSize(this) + d).coerceIn(14f, 40f)
        Prefs.setTextSize(this, v)
        findViewById<TextView>(R.id.tmText).textSize = v
        Ui.toast(this, "글자 크기 ${v.toInt()}")
    }

    // ---- 읽어 주기 ----

    private var tts: TtsReader? = null
    private var ttsVisibleOnly = false
    private var ttsVisiblePage = -1
    private var ttsPresetText: String? = null

    private fun toggleTts() {
        if (pageTotal == 0) return
        val r = tts
        if (r != null && findViewById<View>(R.id.ttsBar).visibility == View.VISIBLE) { stopTts(); return }
        val inTextMode = findViewById<View>(R.id.textModeBox).visibility == View.VISIBLE
        val from = if (inTextMode) tmPageNo else pdfView.currentPage
        ttsVisibleOnly = if (inTextMode) tmVisibleOnly else (pdfView.isZoomedForOcr || pdfView.isImage)
        ttsVisiblePage = from
        ttsPresetText = if (inTextMode && !tmLoadedText.isNullOrBlank()) tmLoadedText else null
        val reader = r ?: TtsReader(
            this,
            { p, done ->
                if (ttsVisibleOnly && p != ttsVisiblePage) {
                    done(null)
                } else if (p == ttsVisiblePage && !ttsPresetText.isNullOrBlank()) {
                    val preset = ttsPresetText
                    ttsPresetText = null
                    done(preset)
                } else {
                    pageTextOf(p, preferVisible = (ttsVisibleOnly || pdfView.isImage) && p == ttsVisiblePage, done = done)
                }
            },
            { if (ttsVisibleOnly) ttsVisiblePage + 1 else pageTotal },
            this
        ).also { tts = it }
        reader.speed = Prefs.ttsSpeed(this)
        findViewById<View>(R.id.ttsBar).visibility = View.VISIBLE
        tintButton(R.id.btnTts, true)
        reader.start(from)
    }

    private fun stopTts() {
        tts?.stop()
        findViewById<View>(R.id.ttsBar).visibility = View.GONE
        tintButton(R.id.btnTts, false)
        if (!Prefs.keepOn(this)) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun updateSpeedLabel() {
        val v = Prefs.ttsSpeed(this)
        findViewById<TextView>(R.id.ttsSpeed).text = (if (v == v.toInt().toFloat()) "${v.toInt()}.0" else "$v") + "배"
    }

    override fun onTtsState(playing: Boolean, page: Int, message: String?) {
        if (isDestroyed) return
        findViewById<TextView>(R.id.ttsPlay).text = if (playing) "⏸" else "▶"
        findViewById<TextView>(R.id.ttsInfo).text = message ?: if (playing) "${page + 1}쪽 읽는 중" else "${page + 1}쪽"
        if (playing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else if (!Prefs.keepOn(this)) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onTtsPage(page: Int) {
        if (isDestroyed) return
        if (findViewById<View>(R.id.textModeBox).visibility == View.VISIBLE) showTextPage(page) else pdfView.goToPage(page)
    }

    override fun onTtsError(message: String, installVoice: Boolean) {
        if (isDestroyed) return
        stopTts()
        val b = AlertDialog.Builder(this).setTitle("읽어 주기를 쓸 수 없습니다").setMessage(message)
            .setNegativeButton("닫기", null)
        if (installVoice) b.setPositiveButton("음성 데이터 설치") { _, _ ->
            try {
                startActivity(Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
            } catch (e: Exception) {
                try { startActivity(Intent("com.android.settings.TTS_SETTINGS")) } catch (e2: Exception) {
                    Ui.toast(this, "휴대폰 설정에서 '글자 읽어주기'를 찾아 한국어 음성을 설치해 주세요.")
                }
            }
        }
        b.show()
        tts?.shutdown(); tts = null
    }

    // ---- 형광펜·펜·메모 ----

    private val annotButtons = HashMap<Int, TextView>()
    private val penColors = intArrayOf(0xFF1F2430.toInt(), 0xFFE53935.toInt(), 0xFF1E63D6.toInt(), 0xFF2E9A4A.toInt())
    private val hlColors = intArrayOf(0xFFFFD400.toInt(), 0xFF7CE36B.toInt(), 0xFFFF7EB6.toInt(), 0xFF6FC8FF.toInt())

    private fun buildAnnotBar() {
        val box = findViewById<LinearLayout>(R.id.annotTools)
        val d = resources.displayMetrics.density
        fun add(id: Int, label: String, click: () -> Unit) {
            val tv = TextView(this)
            tv.text = label
            tv.textSize = 14f
            tv.gravity = android.view.Gravity.CENTER
            tv.setPadding((12 * d).toInt(), 0, (12 * d).toInt(), 0)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (34 * d).toInt())
            lp.marginEnd = (4 * d).toInt()
            tv.layoutParams = lp
            tv.setOnClickListener { click() }
            box.addView(tv)
            annotButtons[id] = tv
        }
        add(1, "✏ 펜") { pickTool(1) }
        add(2, "▌형광펜") { pickTool(2) }
        add(3, "📝 메모") { pickTool(3) }
        add(4, "⌫ 지우개") { pickTool(4) }
        add(10, "● 색") { cycleColor() }
        add(11, "↶ 되돌리기") {
            if (pdfView.annot?.undo() == true) { pdfView.invalidate(); onAnnotChanged() } else Ui.toast(this, "되돌릴 것이 없습니다.")
        }
        add(12, "모두 지우기") {
            val st = pdfView.annot ?: return@add
            if (st.isEmpty) { Ui.toast(this, "지울 표시가 없습니다."); return@add }
            AlertDialog.Builder(this).setMessage("이 문서의 펜·형광펜·메모 ${st.count}개를 모두 지울까요?\n지우면 되살릴 수 없습니다.")
                .setPositiveButton("모두 지우기") { _, _ -> st.clear(); pdfView.invalidate(); onAnnotChanged() }
                .setNegativeButton("취소", null).show()
        }
        add(13, "완료") { setAnnotMode(false) }
    }

    private fun setAnnotMode(on: Boolean) {
        if (on && pdfView.annot == null) return
        findViewById<View>(R.id.annotBar).visibility = if (on) View.VISIBLE else View.GONE
        if (on) {
            if (findViewById<View>(R.id.textModeBox).visibility == View.VISIBLE) closeTextMode()
            pickTool(if (pdfView.annotTool == 0) 2 else pdfView.annotTool)
            Ui.toast(this, "한 손가락으로 그리고, 두 손가락으로 확대·이동합니다.")
        } else {
            pdfView.annotTool = 0
        }
    }

    private fun pickTool(t: Int) {
        pdfView.annotTool = t
        refreshAnnotBar()
    }

    private fun cycleColor() {
        if (pdfView.annotTool == 2) {
            val i = hlColors.indexOf(pdfView.hlColor); pdfView.hlColor = hlColors[(i + 1) % hlColors.size]
        } else {
            if (pdfView.annotTool != 1) pickTool(1)
            val i = penColors.indexOf(pdfView.penColor); pdfView.penColor = penColors[(i + 1) % penColors.size]
        }
        refreshAnnotBar()
    }

    private fun refreshAnnotBar() {
        val pri = Ui.primary(this)
        val d = resources.displayMetrics.density
        for ((id, tv) in annotButtons) {
            val on = id == pdfView.annotTool
            val bg = android.graphics.drawable.GradientDrawable()
            bg.cornerRadius = 17 * d
            bg.setColor(if (on) pri else 0x00000000)
            tv.background = bg
            tv.setTextColor(
                when {
                    on -> 0xFFFFFFFF.toInt()
                    id == 10 -> if (pdfView.annotTool == 2) pdfView.hlColor else pdfView.penColor
                    else -> getColor(R.color.ink)
                }
            )
        }
    }

    override fun onAnnotChanged() {}

    override fun onMemoNew(page: Int, x: Float, y: Float) {
        memoDialog(null) { text -> pdfView.annot?.add(Memo(page, x, y, text)); pdfView.invalidate() }
    }

    override fun onMemoTap(memo: Memo) {
        memoDialog(memo) { text -> memo.text = text; pdfView.annot?.save(); pdfView.invalidate() }
    }

    private fun memoDialog(memo: Memo?, save: (String) -> Unit) {
        val input = EditText(this)
        input.setText(memo?.text ?: "")
        input.minLines = 3
        input.gravity = android.view.Gravity.TOP
        input.hint = "메모를 적어 주세요"
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = FrameLayout(this)
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(input)
        val b = AlertDialog.Builder(this).setTitle(if (memo == null) "새 메모" else "메모").setView(box)
            .setPositiveButton("저장") { _, _ ->
                val t = input.text.toString().trim()
                if (t.isEmpty()) { if (memo != null) { pdfView.annot?.remove(memo); pdfView.invalidate() } }
                else save(t)
            }
            .setNegativeButton("취소", null)
        if (memo != null) b.setNeutralButton("삭제") { _, _ -> pdfView.annot?.remove(memo); pdfView.invalidate() }
        b.show()
    }

    // ---------- v1.5 슬라이드·두 쪽·목차·쪽 모아 보기·암호·링크 ----------

    private var pdfOpener: (() -> ParcelFileDescriptor)? = null
    /** 바꾼 문서(Word·Excel·HWP)의 제목 목록: 쪽, 단계, 제목 */
    @Volatile private var docOutline: List<Triple<Int, Int, String>> = emptyList()
    private val sheetPages = ArrayList<Int>()

    /** 엑셀: 아래쪽 시트 탭(시트가 2개 이상일 때) */
    private fun setupSheetTabs() {
        val sheets = docOutline.filter { it.third.startsWith("시트: ") }
        val bar = findViewById<View>(R.id.sheetBar)
        if (format != DocFormat.EXCEL || sheets.size < 2) { bar.visibility = View.GONE; return }
        val box = findViewById<LinearLayout>(R.id.sheetTabs)
        box.removeAllViews()
        sheetPages.clear()
        val d = resources.displayMetrics.density
        for (s in sheets) {
            sheetPages.add(s.first)
            val tv = TextView(this)
            tv.text = s.third.removePrefix("시트: ")
            tv.textSize = 13f
            tv.maxLines = 1
            tv.setPadding((12 * d).toInt(), (5 * d).toInt(), (12 * d).toInt(), (5 * d).toInt())
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.marginEnd = (4 * d).toInt()
            tv.layoutParams = lp
            val page = s.first
            tv.setOnClickListener { pdfView.goToPage(page) }
            box.addView(tv)
        }
        bar.visibility = View.VISIBLE
        highlightSheet(pdfView.currentPage)
    }

    private fun highlightSheet(page: Int) {
        if (sheetPages.isEmpty()) return
        var cur = 0
        for ((i, p) in sheetPages.withIndex()) if (p <= page) cur = i
        val box = findViewById<LinearLayout>(R.id.sheetTabs)
        val pri = Ui.primary(this)
        for (i in 0 until box.childCount) {
            val tv = box.getChildAt(i) as TextView
            val on = i == cur
            val bg = android.graphics.drawable.GradientDrawable()
            bg.cornerRadius = 14 * resources.displayMetrics.density
            bg.setColor(if (on) pri else 0x14000000)
            tv.background = bg
            tv.setTextColor(if (on) 0xFFFFFFFF.toInt() else getColor(R.color.ink))
            tv.paint.isFakeBoldText = on
            if (on) (findViewById<View>(R.id.sheetBar) as android.widget.HorizontalScrollView)
                .post { (findViewById<View>(R.id.sheetBar) as android.widget.HorizontalScrollView).smoothScrollTo(max(0, tv.left - 40), 0) }
        }
    }

    private fun toggleSlide() {
        if (pageTotal == 0) return
        pdfView.slideMode = !pdfView.slideMode
        if (format != DocFormat.PPT) Prefs.setSlide(this, pdfView.slideMode)
        tintButton(R.id.btnSlide, pdfView.slideMode)
        tintButton(R.id.btnText, false)
        tintButton(R.id.btnTts, false)
        if (docKey.isNotEmpty()) pdfView.annot = AnnotStore.load(this, docKey)
        toolbar.menu.findItem(R.id.action_slide)?.isChecked = pdfView.slideMode
        setFullScreen(true)
        Ui.toast(
            this, when {
                pdfView.isImage && pdfView.slideMode -> "이미지 슬라이드: 좌우로 밀면 같은 폴더의 사진이 넘어갑니다."
                pdfView.isImage -> "이미지 슬라이드를 껐습니다."
                pdfView.slideMode -> "슬라이드: 좌우로 밀면 이어서 넘어갑니다."
                else -> "이어 보기로 바꿨습니다."
            }
        )
    }

    private fun toggleSpread() {
        val v = !Prefs.spread(this)
        Prefs.setSpread(this, v)
        toolbar.menu.findItem(R.id.action_spread)?.isChecked = v
        applySpread()
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        Ui.toast(
            this, when {
                !v -> "두 쪽 보기를 껐습니다."
                land -> "두 쪽을 나란히 보여 줍니다."
                else -> "두 쪽 보기는 휴대폰을 가로로 돌리면 적용됩니다."
            }
        )
    }

    /** 두 쪽 보기는 가로 화면에서만 */
    private fun applySpread() {
        if (pageTotal == 0 || pdfView.isImage) return
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        pdfView.spread = land && Prefs.spread(this) && pageTotal > 1
    }

    private fun showToc() {
        pdfView.loadToc { list0 ->
            val list = if (list0.isNotEmpty()) list0 else docOutline.map { TocItem(it.third, it.first, it.second) }
            if (isDestroyed) return@loadToc
            if (list.isEmpty()) {
                AlertDialog.Builder(this).setTitle("목차")
                    .setMessage("이 문서에는 목차 정보가 없습니다.\n'쪽 모아 보기'로 원하는 쪽을 찾을 수 있습니다.")
                    .setPositiveButton("쪽 모아 보기") { _, _ -> showThumbs() }
                    .setNegativeButton("닫기", null).show()
                return@loadToc
            }
            val labels = list.map { "\u3000".repeat(it.depth) + it.title + "  ·  " + (it.page + 1) + "쪽" }.toTypedArray()
            AlertDialog.Builder(this).setTitle("목차 (${list.size})")
                .setItems(labels) { _, w -> pdfView.goToPage(list[w].page) }
                .setNegativeButton("닫기", null).show()
        }
    }

    /** 쪽 모아 보기: 누를 때만 쪽 그림을 만든다(자동으로 미리 만들지 않음). */
    private fun showThumbs() {
        if (pageTotal == 0) return
        val d = resources.displayMetrics.density
        val cols = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 5 else 3
        val rv = androidx.recyclerview.widget.RecyclerView(this)
        rv.layoutManager = androidx.recyclerview.widget.GridLayoutManager(this, cols)
        rv.setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
        val cellW = (resources.displayMetrics.widthPixels * 0.86f / cols).toInt()
        val cache = android.util.LruCache<Int, android.graphics.Bitmap>(60)
        var dlg: AlertDialog? = null
        rv.adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
            override fun getItemCount() = pageTotal
            override fun onCreateViewHolder(p: ViewGroup, t: Int): androidx.recyclerview.widget.RecyclerView.ViewHolder {
                val box = LinearLayout(this@ViewerActivity)
                box.orientation = LinearLayout.VERTICAL
                box.gravity = android.view.Gravity.CENTER_HORIZONTAL
                box.setPadding((4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (6 * d).toInt())
                val iv = ImageView(this@ViewerActivity)
                iv.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (cellW * 1.3f).toInt())
                iv.scaleType = ImageView.ScaleType.FIT_CENTER
                iv.setBackgroundColor(0x22000000)
                val tv = TextView(this@ViewerActivity)
                tv.textSize = 12f
                tv.gravity = android.view.Gravity.CENTER
                box.addView(iv); box.addView(tv)
                return object : androidx.recyclerview.widget.RecyclerView.ViewHolder(box) {}
            }
            override fun onBindViewHolder(h: androidx.recyclerview.widget.RecyclerView.ViewHolder, pos: Int) {
                val box = h.itemView as LinearLayout
                val iv = box.getChildAt(0) as ImageView
                val tv = box.getChildAt(1) as TextView
                tv.text = "${pos + 1}"
                tv.setTextColor(if (pos == pdfView.currentPage) Ui.primary(this@ViewerActivity) else 0xFF888888.toInt())
                iv.tag = pos
                val b = cache.get(pos)
                if (b != null) iv.setImageBitmap(b) else {
                    iv.setImageDrawable(null)
                    pdfView.renderThumbnail(pos, cellW) { bmp ->
                        if (bmp != null) {
                            cache.put(pos, bmp)
                            if (iv.tag == pos) iv.setImageBitmap(bmp)
                        }
                    }
                }
                box.setOnClickListener { dlg?.dismiss(); pdfView.goToPage(pos) }
            }
        }
        rv.scrollToPosition(pdfView.currentPage)
        dlg = AlertDialog.Builder(this).setTitle("쪽 모아 보기 ($pageTotal 쪽)").setView(rv)
            .setNegativeButton("닫기", null).show()
    }

    override fun onPasswordNeeded(wrong: Boolean) {
        loadingBox.visibility = View.GONE
        val input = EditText(this)
        input.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        input.hint = "암호"
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = FrameLayout(this)
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(input)
        AlertDialog.Builder(this)
            .setTitle(if (wrong) "암호가 맞지 않습니다" else "암호가 걸린 PDF")
            .setMessage(if (wrong) "다시 넣어 주세요." else "이 문서를 열려면 암호를 넣어 주세요.")
            .setView(box)
            .setCancelable(false)
            .setPositiveButton("열기") { _, _ ->
                val op = pdfOpener ?: return@setPositiveButton
                loadingBox.visibility = View.VISIBLE
                loadingText.text = "문서를 여는 중…"
                pdfView.open(op, input.text.toString())
            }
            .setNegativeButton("닫기") { _, _ -> finish() }
            .show()
    }

    override fun onLinkUri(uri: String) {
        val u = uri.trim()
        AlertDialog.Builder(this).setTitle("링크 열기")
            .setMessage("문서 안의 링크입니다. 이 주소를 열까요?\n\n$u")
            .setPositiveButton("열기") { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
                } catch (e: Exception) {
                    Ui.toast(this, "이 링크를 열 수 있는 앱이 없습니다.")
                }
            }
            .setNegativeButton("취소", null).show()
    }

    override fun onLoaded(pageCount: Int) {
        pageTotal = pageCount
        // PPT 는 처음부터 슬라이드로, 그 밖에는 마지막으로 고른 방식 (이미지도 슬라이드 지원)
        pdfView.slideMode = format == DocFormat.PPT || Prefs.slide(this)
        if (!pdfView.isImage) applySpread()
        findViewById<View>(R.id.btnSlide).visibility = View.VISIBLE
        tintButton(R.id.btnSlide, pdfView.slideMode)
        tintButton(R.id.btnText, false)
        tintButton(R.id.btnTts, false)
        if (docKey.isNotEmpty()) pdfView.annot = AnnotStore.load(this, docKey)
        toolbar.menu.findItem(R.id.action_slide)?.isChecked = pdfView.slideMode
        toolbar.menu.findItem(R.id.action_spread)?.isChecked = Prefs.spread(this)
        setupSheetTabs()
        // 설정(전체화면/일반화면)에 맞춰 초기 화면 상태 적용
        val fd = Prefs.fullDisplay(this)
        pdfView.fullDisplay = fd
        pdfView.freeStretch = Prefs.freeStretch(this)
        setFullScreen(fd)
        for (id in intArrayOf(R.id.action_toc, R.id.action_thumbs, R.id.action_spread))
            toolbar.menu.findItem(id)?.isVisible = !pdfView.isImage
        toolbar.menu.findItem(R.id.action_slide)?.isVisible = true
        loadingBox.visibility = View.GONE
        toolbar.subtitle = null
        if (pdfView.isImage) {
            pdfView.aiEnabled = false
            val curId = intent.getStringExtra(EXTRA_PATH) ?: intent.data?.toString()
            val idx = NavPlaylist.syncIndex(curId)
            if (idx >= 0 && NavPlaylist.items.size > 1) {
                pagePill.text = "${idx + 1} / ${NavPlaylist.items.size}"
                pagePill.visibility = View.VISIBLE
            }
            if (pdfView.night) {
                pdfView.nightInvert = false
                checkImageHasText { hasText ->
                    if (!isDestroyed && pdfView.night) pdfView.nightInvert = hasText
                }
            }
        }
        if (Prefs.resume(this)) {
            Prefs.lastPos(this, docKey)?.let { (pg, _) ->
                if (pg in 1 until pageCount) {
                    pdfView.goToPage(pg)
                }
            }
        }
        toolbar.menu.findItem(R.id.action_lock)?.isChecked = pdfView.zoomLocked
    }

    override fun onPageChanged(page: Int) {
        updatePill(page)
        highlightSheet(page)
    }

    private fun updatePill(page: Int) {
        val mark = if (docKey.isNotEmpty() && Prefs.bookmarks(this, docKey).contains(page)) "★ " else ""
        pagePill.text = "$mark${page + 1} / $pageTotal"
    }

    override fun onZoomChanged(zoom: Float) {
        zoomPill.text = "${Math.round(zoom * 100)}%"
        zoomPill.animate().cancel()
        zoomPill.alpha = 1f
        pagePill.removeCallbacks(hideZoomPill)
        pagePill.postDelayed(hideZoomPill, 1500)
        zoomSheet?.update(zoom)
    }

    override fun onStretchChanged(label: String) {
        zoomPill.text = label
        zoomPill.animate().cancel()
        zoomPill.alpha = 1f
        pagePill.removeCallbacks(hideZoomPill)
        pagePill.postDelayed(hideZoomPill, 1500)
    }

    override fun onError(message: String) {
        loadingBox.visibility = View.GONE
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle("열 수 없음")
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton("확인") { _, _ -> finish() }
            .show()
    }
}
