package com.bf.allreader

import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.navigation.NavigationBarView
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import androidx.appcompat.widget.SearchView
import com.google.android.material.switchmaterial.SwitchMaterial

class MainActivity : AppCompatActivity() {

    companion object {
        private val PICK_TYPES = arrayOf(
            "application/pdf", "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-excel", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-powerpoint", "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/x-hwp", "application/haansofthwp", "application/vnd.hancom.hwp",
            "application/hwp+zip", "application/vnd.hancom.hwpx",
            "image/jpeg", "image/png", "image/gif", "image/bmp", "image/webp", "text/plain",
            "audio/*", "video/*",
            "application/octet-stream"
        )

        /** 화면을 돌려 다시 만들어질 때 목록을 다시 찾지 않도록 잠시 보관한다. */
        private var cachedDocs: List<DocFile>? = null
    }

    private enum class Tab { HOME, FOLDER, RECENT, FAV, SETTINGS }

    private lateinit var repo: FileRepository
    private lateinit var adapter: FileAdapter
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var progress: ProgressBar
    private lateinit var permBox: View
    private lateinit var settingsPanel: View
    private lateinit var tabsRow: LinearLayout
    private lateinit var toolbar: MaterialToolbar
    private val tabViews = ArrayList<Triple<DocFormat?, TextView, View>>()
    private var landscape = false

    private var allDocs: List<DocFile> = emptyList()
    private var scanned = false
    private var scanning = false
    private var tab = Tab.HOME
    private var filter: DocFormat? = null
    private var query = ""
    private var appTitle: TextView? = null
    private lateinit var bottomNavView: NavigationBarView

    private val pickPdf = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) {
            }
            openUri(uri)
        }
    }

    private val writePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val legacyPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh(true) }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(Ui.wrapFontScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.applyTheme(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val bottomNav = findViewById<NavigationBarView>(R.id.bottomNav)
        Ui.setupEdges(this, findViewById(R.id.root), findViewById(R.id.topBar), bottomNav, landscape)
        tab = when (Prefs.startTab(this)) {
            1 -> Tab.RECENT
            2 -> Tab.FAV
            else -> Tab.HOME
        }
        savedInstanceState?.let { st ->
            tab = try { Tab.valueOf(st.getString("tab") ?: "HOME") } catch (e: Exception) { Tab.HOME }
            filter = st.getString("filter")?.let { n -> DocFormat.entries.firstOrNull { it.name == n } }
        }
        repo = FileRepository(this)
        if (cachedDocs != null) {
            allDocs = cachedDocs!!
            scanned = true
        } else {
            val disk = repo.loadCachedDocuments()
            if (disk.isNotEmpty()) {
                allDocs = disk
                cachedDocs = disk
            }
        }
        list = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        progress = findViewById(R.id.progress)
        permBox = findViewById(R.id.permBox)
        settingsPanel = findViewById(R.id.settingsPanel)
        tabsRow = findViewById(R.id.tabs)

        adapter = FileAdapter(
            onClick = { openDoc(it) },
            onStar = {
                repo.toggleFavorite(it.id)
                if (tab == Tab.FAV) showList()
            },
            isFavorite = { repo.isFavorite(it.id) },
            onInfo = { showFileInfo(it) },
            onShare = { d ->
                if (d.isUri) DocShare.share(this, null, Uri.parse(d.id), d.name)
                else DocShare.share(this, java.io.File(d.id), null, d.name)
            },
            onFileOp = { d, op -> fileOp(d, op) }
        )
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter

        toolbar = findViewById(R.id.toolbar)
        toolbar.setNavigationOnClickListener { showDrawer() }
        toolbar.inflateMenu(R.menu.main_menu)
        val searchItem = toolbar.menu.findItem(R.id.action_search)
        if (landscape) {
            searchItem.setOnActionExpandListener(object : android.view.MenuItem.OnActionExpandListener {
                override fun onMenuItemActionExpand(item: android.view.MenuItem): Boolean {
                    askSearch(); return false
                }
                override fun onMenuItemActionCollapse(item: android.view.MenuItem): Boolean = true
            })
        }
        (searchItem.actionView as? SearchView)?.let { sv ->
            sv.queryHint = "파일 이름 찾기"
            sv.maxWidth = Int.MAX_VALUE
            sv.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(q: String?): Boolean {
                    sv.clearFocus()
                    return true
                }

                override fun onQueryTextChange(q: String?): Boolean {
                    query = q?.trim() ?: ""
                    if (tab != Tab.SETTINGS) showList()
                    return true
                }
            })
        }
        setupSettings()

        buildTabs()

        bottomNavView = bottomNav
        bottomNav.selectedItemId = when (tab) {
            Tab.FOLDER -> R.id.nav_folder
            Tab.RECENT -> R.id.nav_recent
            Tab.FAV -> R.id.nav_fav
            Tab.SETTINGS -> R.id.nav_settings
            else -> R.id.nav_home
        }
        bottomNav.setOnItemSelectedListener { item ->
            tab = when (item.itemId) {
                R.id.nav_folder -> Tab.FOLDER
                R.id.nav_recent -> Tab.RECENT
                R.id.nav_fav -> Tab.FAV
                R.id.nav_settings -> Tab.SETTINGS
                else -> Tab.HOME
            }
            showList()
            true
        }

        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val root = android.os.Environment.getExternalStorageDirectory()
                val cur = folder
                if (tab == Tab.FOLDER && cur != null && cur.absolutePath != root.absolutePath && cur.parentFile != null) {
                    folder = cur.parentFile
                    showList()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })

        findViewById<View>(R.id.permButton).setOnClickListener { requestAccess() }
        findViewById<View>(R.id.pickButton).setOnClickListener { pickPdf.launch(PICK_TYPES) }

        if (!Prefs.formatPromptShown(this)) {
            window.decorView.post { if (!isFinishing && !isDestroyed) showFormatSelectDialog(true) }
        }
    }

    private fun setupSettings() {
        findViewById<View>(R.id.setFormats).setOnClickListener { showFormatSelectDialog(false) }
        updateFormatSummary()
        findViewById<View>(R.id.setPerm).setOnClickListener { requestAccess() }
        findViewById<View>(R.id.clearRecent).setOnClickListener {
            AlertDialog.Builder(this)
                .setMessage("최근 연 문서 목록을 지울까요?")
                .setPositiveButton("지우기") { _, _ ->
                    repo.clearRecents()
                    Ui.toast(this, "최근 기록을 지웠습니다.")
                }
                .setNegativeButton("취소", null)
                .show()
        }
        findViewById<View>(R.id.clearMarks).setOnClickListener {
            AlertDialog.Builder(this)
                .setMessage("모든 문서의 북마크와 마지막 위치 기록을 지울까요?")
                .setPositiveButton("지우기") { _, _ ->
                    Prefs.clearAll(this)
                    Ui.toast(this, "북마크와 위치 기록을 지웠습니다.")
                }
                .setNegativeButton("취소", null)
                .show()
        }
        fun bind(id: Int, get: Boolean, set: (Boolean) -> Unit) {
            val sw = findViewById<SwitchMaterial>(id)
            sw.isChecked = get
            sw.setOnCheckedChangeListener { _, v -> set(v) }
        }
        val tvFullSub = findViewById<TextView>(R.id.tvFullDisplaySub)
        fun updateFullSub(on: Boolean) {
            tvFullSub?.text = if (on) "전체화면 (기본 · 가로/세로 화면 가득 채움)"
            else "일반화면 (원본 전체가 잘리지 않고 다 보임)"
        }
        updateFullSub(Prefs.fullDisplay(this))
        bind(R.id.swFullDisplay, Prefs.fullDisplay(this)) {
            Prefs.setFullDisplay(this, it)
            updateFullSub(it)
            Ui.toast(
                this,
                if (it) "전체화면: 문서·이미지·동영상을 화면 가득 채워 표시합니다."
                else "일반화면: 문서·이미지·동영상 전체 원본이 다 보이도록 표시합니다."
            )
        }
        bind(R.id.swFreeStretch, Prefs.freeStretch(this)) {
            Prefs.setFreeStretch(this, it)
            Ui.toast(
                this,
                if (it) "가로·세로 비율 자유 변형 켜짐 (수직/수평 ±10° 핀치로 0.5~2.0배)"
                else "가로·세로 비율 자유 변형 꺼짐 (기본 전체 비율 확대/축소)"
            )
        }
        bind(R.id.swNight, Prefs.night(this)) {
            Prefs.setNight(this, it)
            Ui.toast(this, if (it) "문서 야간 모드: 문서를 열면 쪽이 어둡게 보입니다." else "문서 야간 모드를 껐습니다.")
        }
        bind(R.id.swKeepOn, Prefs.keepOn(this)) {
            Prefs.setKeepOn(this, it)
            Ui.toast(this, if (it) "문서를 보는 동안 화면이 꺼지지 않습니다." else "화면 꺼짐 방지를 껐습니다.")
        }
        bind(R.id.swResume, Prefs.resume(this)) {
            Prefs.setResume(this, it)
            Ui.toast(this, if (it) "문서를 다시 열면 보던 곳에서 시작합니다." else "문서를 항상 첫 쪽부터 엽니다.")
        }
        bind(R.id.swLock, Prefs.lockDefault(this)) {
            Prefs.setLockDefault(this, it)
            Ui.toast(this, if (it) "문서를 열면 확대 고정 상태로 시작합니다." else "확대 고정 없이 시작합니다.")
        }
        findViewById<View>(R.id.rowTheme).setOnClickListener { chooseTheme() }
        findViewById<View>(R.id.rowAccent).setOnClickListener { chooseAccent() }
        findViewById<View>(R.id.rowSort).setOnClickListener { chooseSort() }
        findViewById<View>(R.id.rowStart).setOnClickListener { chooseStart() }
        findViewById<View>(R.id.clearCache).setOnClickListener {
            val dir = java.io.File(cacheDir, "converted")
            val n = dir.listFiles()?.sumOf { it.length() } ?: 0L
            AlertDialog.Builder(this)
                .setMessage("변환해 둔 문서 사본(${FileAdapter.sizeText(n)})을 지울까요?\n원본 파일은 지워지지 않습니다. 다음에 열 때 다시 변환합니다.")
                .setPositiveButton("지우기") { _, _ ->
                    dir.listFiles()?.forEach { it.delete() }
                    java.io.File(cacheDir, "share").listFiles()?.forEach { it.delete() }
                    updateSettingValues()
                    Ui.toast(this, "임시 파일을 지웠습니다.")
                }
                .setNegativeButton("취소", null)
                .show()
        }
        updateSettingValues()
    }

    private val sortNames = listOf("최근 수정순", "이름순", "크기순")
    private val startNames = listOf("홈", "최근", "즐겨찾기")

    private fun updateSettingValues() {
        findViewById<TextView>(R.id.valTheme).text = listOf("휴대폰 설정", "라이트", "다크")[Prefs.theme(this)]
        findViewById<TextView>(R.id.valAccent).text = Ui.accentName(this)
        findViewById<TextView>(R.id.valSort).text = sortNames[Prefs.sort(this)]
        findViewById<TextView>(R.id.valStart).text = startNames[Prefs.startTab(this)]
        val n = java.io.File(cacheDir, "converted").listFiles()?.sumOf { it.length() } ?: 0L
        findViewById<TextView>(R.id.valCache).text = FileAdapter.sizeText(n)
    }

    private fun chooseTheme() {
        AlertDialog.Builder(this)
            .setTitle("화면 테마")
            .setSingleChoiceItems(Ui.THEMES.toTypedArray(), Prefs.theme(this)) { d, which ->
                d.dismiss()
                if (which != Prefs.theme(this)) {
                    Prefs.setTheme(this, which)
                    Ui.applyTheme(this)   // 바로 화면이 다시 그려진다
                    updateSettingValues()
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun chooseAccent() {
        val d = resources.displayMetrics.density
        val grid = LinearLayout(this)
        grid.orientation = LinearLayout.VERTICAL
        val pad = (16 * d).toInt()
        grid.setPadding(pad, (8 * d).toInt(), pad, 0)
        var dialog: AlertDialog? = null
        for ((info, color) in Ui.ACCENTS) {
            val row = LinearLayout(this)
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
            row.setBackgroundResource(android.R.drawable.list_selector_background)
            val dot = View(this)
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
            row.addView(dot, LinearLayout.LayoutParams((28 * d).toInt(), (28 * d).toInt()))
            val tv = TextView(this)
            tv.text = info.first + if (info.second == Prefs.accent(this)) "  ✓" else ""
            tv.textSize = 16f
            tv.setTextColor(getColor(R.color.ink))
            tv.setPadding((14 * d).toInt(), 0, 0, 0)
            row.addView(tv)
            row.setOnClickListener {
                dialog?.dismiss()
                if (info.second != Prefs.accent(this)) {
                    Prefs.setAccent(this, info.second)
                    recreate()
                }
            }
            grid.addView(row)
        }
        dialog = AlertDialog.Builder(this).setTitle("강조 색").setView(grid).setNegativeButton("취소", null).show()
    }

    private fun chooseSort() {
        AlertDialog.Builder(this)
            .setTitle("목록 정렬")
            .setSingleChoiceItems(sortNames.toTypedArray(), Prefs.sort(this)) { d, which ->
                d.dismiss()
                Prefs.setSort(this, which)
                updateSettingValues()
                Ui.toast(this, "목록을 ${sortNames[which]}으로 보여 줍니다.")
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun chooseStart() {
        AlertDialog.Builder(this)
            .setTitle("시작 화면")
            .setSingleChoiceItems(startNames.toTypedArray(), Prefs.startTab(this)) { d, which ->
                d.dismiss()
                Prefs.setStartTab(this, which)
                updateSettingValues()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    // ---------- ☰ 메뉴 판 ----------

    private fun showDrawer() {
        val v = layoutInflater.inflate(R.layout.drawer_menu, null)
        val d = resources.displayMetrics.density
        val anchor = findViewById<View>(R.id.topBar)
        val landscapeNow = landscape
        val root = findViewById<View>(R.id.root)
        // 너비: 가로 = 왼쪽 초록 띠와 같게, 세로 = 이전의 절반(약 130dp)
        val w = if (landscapeNow) anchor.width else (130 * d).toInt()
        v.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        // 시작 위치: 가로 = ☰ 줄 바로 아래, 세로 = 초록 영역(탭 줄 포함) 바로 아래
        val top = if (landscapeNow) toolbar else anchor
        val loc = IntArray(2)
        top.getLocationInWindow(loc)
        val rloc = IntArray(2)
        root.getLocationInWindow(rloc)
        val below = loc[1] + top.height
        val bottomEdge = rloc[1] + root.height - root.paddingBottom
        val avail = bottomEdge - below
        // 가로: 아래 끝까지 채워 초록 띠가 보이지 않게, 세로: 내용만큼(화면 넘지 않게)
        val h = if (landscapeNow) avail else minOf(v.measuredHeight, avail - (8 * d).toInt())
        val pop = android.widget.PopupWindow(v, w, h, true)
        pop.elevation = 10 * d
        pop.isOutsideTouchable = true
        pop.animationStyle = android.R.style.Animation_Dialog
        fun on(id: Int, action: () -> Unit) = v.findViewById<View>(id).setOnClickListener {
            pop.dismiss()
            action()
        }
        on(R.id.dmOpen) { pickPdf.launch(PICK_TYPES) }
        on(R.id.dmGoogleDrive) { startActivity(Intent(this, CloudDriveActivity::class.java)) }
        on(R.id.dmCloudSystem) { pickPdf.launch(PICK_TYPES) }
        on(R.id.dmRefresh) { refresh(true); Ui.toast(this, "목록을 고칩니다.") }
        on(R.id.dmRecent) { bottomNavView.selectedItemId = R.id.nav_recent }
        on(R.id.dmFav) { bottomNavView.selectedItemId = R.id.nav_fav }
        on(R.id.dmTheme) { chooseTheme() }
        on(R.id.dmAccent) { chooseAccent() }
        on(R.id.dmSettings) { bottomNavView.selectedItemId = R.id.nav_settings }
        on(R.id.dmHelp) { showHelp() }
        on(R.id.dmAbout) { showAbout() }
        // 위 막대(☰가 있는 줄) 바로 아래, 왼쪽 끝에 붙여 연다
        pop.showAsDropDown(top, 0, 0)
    }

    private fun askSearch() {
        val d = resources.displayMetrics.density
        val input = android.widget.EditText(this)
        input.hint = "파일 이름"
        input.setText(query)
        input.setSingleLine()
        val pad = (20 * d).toInt()
        input.setPadding(pad, pad / 2, pad, pad / 2)
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) {
                query = e?.toString()?.trim() ?: ""
                if (tab != Tab.SETTINGS) showList()
            }
        })
        AlertDialog.Builder(this)
            .setTitle("파일 찾기")
            .setView(input)
            .setPositiveButton("확인", null)
            .setNegativeButton("지우기") { _, _ -> query = ""; showList() }
            .show()
        input.requestFocus()
    }

    private fun showHelp() {
        AlertDialog.Builder(this)
            .setTitle("사용 방법")
            .setMessage(
                "• 형식 탭: 전체·PDF·WORD·PPT·EXCEL·HWP·IMG·TXT 중 고르기\n" +
                    "• 🔍 홈: 파일 이름 찾기 / 문서: 글자 찾기\n" +
                    "• 문서에서 두 번 누르기: 전체 화면 ↔ 원래 화면\n" +
                    "• 문서에서 길게 누르기: 그 쪽 글자 복사\n" +
                    "• 두 손가락 벌리기·오므리기: 확대·축소 (25~5000%)\n" +
                    "• 아래 [야간]: 쪽 어둡게, [북마크]: 쪽 표시\n" +
                    "• 문서 화면 ⋮: 쪽 이동·화면 돌리기·확대 고정·인쇄·공유\n" +
                    "• 목록 ☆: 즐겨찾기, ⋮: 열기·정보·공유"
            )
            .setPositiveButton("확인", null)
            .show()
    }

    /** 앱 이름 오른쪽에 지금 보는 목록 이름(최근·즐겨찾기)을 작게 붙인다. */
    private fun setHeader(sub: String?) {
        val b = SpannableStringBuilder("All Reader")
        if (sub != null) {
            val st = b.length
            b.append("  ").append(sub)
            b.setSpan(RelativeSizeSpan(0.72f), st, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            b.setSpan(ForegroundColorSpan(0xFFFFD6D6.toInt()), st, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // 가로 화면은 좁은 띠라 이름을 쓰지 않는다(☰ · 🔍만)
        toolbar.title = if (landscape) "" else b
        toolbar.subtitle = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("tab", tab.name)
        outState.putString("filter", filter?.name)
    }

    override fun onResume() {
        super.onResume()
        refresh(false)
    }

    private fun refresh(force: Boolean) {
        if (repo.hasStorageAccess() && (!scanned || force)) {
            scan(force)
        } else {
            showList()
        }
    }

    private fun scan(force: Boolean = false) {
        if (scanning) return
        scanning = true
        val silent = !force && allDocs.isNotEmpty()
        if (!silent) progress.visibility = View.VISIBLE
        showList()
        Thread {
            val docs = repo.scanDocumentsProgressive(
                onPartial = if (silent) null else { partial ->
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        allDocs = partial
                        progress.visibility = View.GONE
                        showList()
                    }
                }
            )
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                allDocs = docs
                cachedDocs = docs
                scanned = true
                scanning = false
                progress.visibility = View.GONE
                showList()
            }
        }.start()
    }

    private fun showList() {
        val settings = tab == Tab.SETTINGS
        settingsPanel.visibility = if (settings) View.VISIBLE else View.GONE
        tabsRow.visibility = if (settings) View.GONE else View.VISIBLE
        if (settings) {
            setHeader("설정")
            list.visibility = View.GONE
            permBox.visibility = View.GONE
            empty.visibility = View.GONE
            return
        }
        if ((tab == Tab.HOME || tab == Tab.FOLDER) && !repo.hasStorageAccess()) {
            permBox.visibility = View.VISIBLE
            list.visibility = View.GONE
            empty.visibility = View.GONE
            return
        }
        permBox.visibility = View.GONE
        if (tab == Tab.FOLDER) {
            showFolder()
            return
        }
        val base = when (tab) {
            Tab.RECENT -> repo.recents()
            Tab.FAV -> repo.favoriteDocs(allDocs)
            else -> allDocs
        }
        val f = filter
        // '전체'에는 일반 문서만 보이고, 사진은 IMG, 오디오·동영상은 AUDIO/VIDEO 탭에서 보인다.
        var shown = if (f == null) base.filter { (it.format != DocFormat.IMG && it.format?.isMedia != true) || tab != Tab.HOME }
        else base.filter { it.format == f }
        if (query.isNotEmpty()) shown = shown.filter { it.name.contains(query, ignoreCase = true) }
        if (tab != Tab.RECENT) shown = when (Prefs.sort(this)) {
            1 -> shown.sortedBy { it.name.lowercase() }
            2 -> shown.sortedByDescending { it.size }
            else -> shown.sortedByDescending { it.modified }
        }
        lastShown = shown
        adapter.submit(shown)
        list.visibility = View.VISIBLE
        setHeader(
            when (tab) {
                Tab.RECENT -> "최근"
                Tab.FAV -> "즐겨찾기"
                else -> null
            }
        )
        val loading = tab == Tab.HOME && scanning
        empty.visibility = if (shown.isEmpty() && !loading) View.VISIBLE else View.GONE
        empty.text = when (tab) {
            Tab.RECENT -> getString(R.string.empty_recent)
            Tab.FAV -> getString(R.string.empty_fav)
            else -> if (scanning) "" else if (f == null) getString(R.string.empty_all) else getString(R.string.empty_fmt, f.localizedTabLabel())
        }
        if (query.isNotEmpty() && shown.isEmpty()) empty.text = getString(R.string.empty_search, query)
    }

    /**
     * 형식 탭(전체·PDF·WORD·PPT·EXCEL·HWP·IMG·TXT).
     * 세로 화면 = 남색 막대 아래 한 줄(고른 탭에 흰 밑줄), 가로 화면 = 왼쪽 띠에 세로로(고른 탭 왼쪽에 흰 막대).
     */
    private fun buildTabs() {
        val d = resources.displayMetrics.density
        val options = listOf<DocFormat?>(null) + DocFormat.entries
        tabsRow.removeAllViews()
        tabViews.clear()
        for (fmt in options) {
            val name = TextView(this)
            name.text = fmt?.localizedTabLabel() ?: getString(R.string.tab_all)
            name.maxLines = 1
            name.setTextColor(0xFFFFFFFF.toInt())
            val bar = View(this)
            bar.setBackgroundColor(0xFFFFFFFF.toInt())
            val box = LinearLayout(this)
            if (landscape) {
                box.orientation = LinearLayout.HORIZONTAL
                box.gravity = Gravity.CENTER_VERTICAL
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (32 * d).toInt())
                lp.setMargins((6 * d).toInt(), (2 * d).toInt(), (6 * d).toInt(), (2 * d).toInt())
                box.layoutParams = lp
                // 형식 색 점(전체 = 흰색)
                bar.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(fmt?.color ?: 0xFFFFFFFF.toInt())
                    setStroke((1 * d).toInt(), 0xCCFFFFFF.toInt())
                }
                bar.layoutParams = LinearLayout.LayoutParams((8 * d).toInt(), (8 * d).toInt()).apply {
                    marginStart = (10 * d).toInt()
                }
                name.textSize = 14f
                name.letterSpacing = 0.04f
                name.setPadding((10 * d).toInt(), 0, (4 * d).toInt(), 0)
                box.addView(bar)
                box.addView(name)
            } else {
                box.orientation = LinearLayout.VERTICAL
                box.gravity = Gravity.CENTER_HORIZONTAL
                box.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.MATCH_PARENT
                )
                name.textSize = 13f
                name.gravity = Gravity.CENTER
                name.setPadding((11 * d).toInt(), 0, (11 * d).toInt(), 0)
                name.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, 0, 1f)
                bar.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (3 * d).toInt()).apply {
                    marginStart = (8 * d).toInt()
                    marginEnd = (8 * d).toInt()
                }
                box.addView(name)
                box.addView(bar)
            }
            box.isClickable = true
            if (!landscape) box.setBackgroundResource(android.R.drawable.list_selector_background)
            box.setOnClickListener {
                filter = fmt
                highlightTabs()
                if (tab == Tab.SETTINGS) return@setOnClickListener
                showList()
                list.scrollToPosition(0)
            }
            tabsRow.addView(box)
            tabViews.add(Triple(fmt, name, bar))
        }
        highlightTabs()
    }

    private fun highlightTabs() {
        for ((fmt, name, bar) in tabViews) {
            val selected = fmt == filter
            name.setTextColor(if (selected) 0xFFFFFFFF.toInt() else 0xB3FFFFFF.toInt())
            name.paint.isFakeBoldText = selected
            name.invalidate()
            if (landscape) {
                // 선택한 탭: 반투명 흰 둥근 바탕, 점은 늘 보임
                val box = name.parent as View
                box.background = if (selected) GradientDrawable().apply {
                    cornerRadius = 9 * resources.displayMetrics.density
                    setColor(0x33FFFFFF)
                } else null
                bar.alpha = if (selected) 1f else 0.75f
            } else {
                bar.visibility = if (selected) View.VISIBLE else View.INVISIBLE
            }
        }
    }

    // ---------- v1.5 폴더 보기 · 파일 이름 바꾸기·복사·삭제 ----------

    private var lastShown: List<DocFile> = emptyList()
    private var folder: java.io.File? = null

    private fun showFolder() {
        val root = android.os.Environment.getExternalStorageDirectory()
        val dir = folder?.takeIf { it.isDirectory } ?: root
        folder = dir
        val kids = try { dir.listFiles()?.toList() ?: emptyList() } catch (e: Exception) { emptyList() }
        val dirs = kids.filter { it.isDirectory && !it.name.startsWith(".") }
            .sortedBy { it.name.lowercase() }
            .map { DocFile(it.absolutePath, it.name, -1, 0, null, isDir = true) }
        var files = kids.filter { it.isFile && !it.name.startsWith(".") }
            .mapNotNull { f -> DocFormat.fromName(f.name)?.let { DocFile(f.absolutePath, f.name, f.length(), f.lastModified(), it) } }
        val f = filter
        if (f != null) files = files.filter { it.format == f }
        if (query.isNotEmpty()) files = files.filter { it.name.contains(query, ignoreCase = true) }
        files = when (Prefs.sort(this)) {
            1 -> files.sortedBy { it.name.lowercase() }
            2 -> files.sortedByDescending { it.size }
            else -> files.sortedByDescending { it.modified }
        }
        val shown = ArrayList<DocFile>()
        val rel = dir.absolutePath.removePrefix(root.absolutePath).ifEmpty { "/" }
        if (dir.absolutePath != root.absolutePath) shown.add(DocFile(dir.parentFile?.absolutePath ?: root.absolutePath, "위로  ·  $rel", -1, 0, null, isUp = true))
        shown.addAll(dirs)
        shown.addAll(files)
        lastShown = shown
        adapter.submit(shown)
        list.visibility = View.VISIBLE
        list.scrollToPosition(0)
        setHeader(if (rel == "/") "폴더" else dir.name)
        empty.visibility = if (dirs.isEmpty() && files.isEmpty()) View.VISIBLE else View.GONE
        empty.text = if (f == null) "이 폴더에는 볼 수 있는 문서가 없습니다." else "이 폴더에는 ${f.label} 파일이 없습니다."
    }

    /** 파일 작업: 1 이름 바꾸기, 2 복사본 만들기, 3 삭제 */
    private fun fileOp(d: DocFile, op: Int) {
        val f = java.io.File(d.id)
        if (!f.exists()) { Ui.toast(this, "파일을 찾을 수 없습니다."); return }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            writePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            Ui.toast(this, "파일을 바꾸려면 '저장 공간' 권한을 허용해 주세요.")
            return
        }
        when (op) {
            1 -> {
                val input = android.widget.EditText(this)
                input.setText(f.name)
                val dot = f.name.lastIndexOf('.')
                input.setSelection(0, if (dot > 0) dot else f.name.length)
                val pad = (20 * resources.displayMetrics.density).toInt()
                val box = android.widget.FrameLayout(this)
                box.setPadding(pad, pad / 2, pad, 0)
                box.addView(input)
                AlertDialog.Builder(this).setTitle("이름 바꾸기").setView(box)
                    .setPositiveButton("바꾸기") { _, _ ->
                        var name = input.text.toString().trim()
                        if (name.isEmpty() || name.contains('/') || name.startsWith(".")) {
                            Ui.toast(this, "쓸 수 없는 이름입니다."); return@setPositiveButton
                        }
                        if (dot > 0 && !name.contains('.')) name += f.name.substring(dot)
                        val to = java.io.File(f.parentFile, name)
                        if (to.exists()) { Ui.toast(this, "같은 이름의 파일이 이미 있습니다."); return@setPositiveButton }
                        if (f.renameTo(to)) {
                            if (repo.isFavorite(f.absolutePath)) { repo.toggleFavorite(f.absolutePath); repo.toggleFavorite(to.absolutePath) }
                            afterFileChange(listOf(f.absolutePath), listOf(to))
                            Ui.toast(this, "이름을 바꿨습니다.")
                        } else Ui.toast(this, "이름을 바꾸지 못했습니다(권한이 없을 수 있습니다).")
                    }
                    .setNegativeButton("취소", null).show()
            }
            2 -> {
                val base = f.nameWithoutExtension
                val ext = if (f.extension.isEmpty()) "" else "." + f.extension
                var n = 1
                var to = java.io.File(f.parentFile, "$base (복사본)$ext")
                while (to.exists()) { n++; to = java.io.File(f.parentFile, "$base (복사본 $n)$ext") }
                val target = to
                Thread {
                    val ok = try { f.copyTo(target); true } catch (e: Exception) { target.delete(); false }
                    runOnUiThread {
                        if (ok) { afterFileChange(emptyList(), listOf(target)); Ui.toast(this, "'${target.name}'을(를) 만들었습니다.") }
                        else Ui.toast(this, "복사하지 못했습니다(저장 공간이 부족하거나 권한이 없습니다).")
                    }
                }.start()
            }
            3 -> AlertDialog.Builder(this).setTitle("파일 삭제")
                .setMessage("'${f.name}'을(를) 삭제할까요?\n삭제한 파일은 되살릴 수 없습니다.")
                .setPositiveButton("삭제") { _, _ ->
                    if (f.delete()) {
                        if (repo.isFavorite(f.absolutePath)) repo.toggleFavorite(f.absolutePath)
                        afterFileChange(listOf(f.absolutePath), emptyList())
                        Ui.toast(this, "삭제했습니다.")
                    } else Ui.toast(this, "삭제하지 못했습니다(권한이 없을 수 있습니다).")
                }
                .setNegativeButton("취소", null).show()
        }
    }

    /** 목록을 다시 찾지 않고 바로 고치고, 미디어 저장소에도 알린다. */
    private fun afterFileChange(removed: List<String>, added: List<java.io.File>) {
        val list = allDocs.filter { it.id !in removed }.toMutableList()
        for (a in added) DocFormat.fromName(a.name)?.let { list.add(DocFile(a.absolutePath, a.name, a.length(), a.lastModified(), it)) }
        allDocs = list
        cachedDocs = list
        Thread { repo.saveCachedDocuments(list) }.start()
        android.media.MediaScannerConnection.scanFile(this, (removed + added.map { it.absolutePath }).toTypedArray(), null, null)
        showList()
    }

    private fun showFileInfo(d: DocFile) {
        val size = if (d.size >= 0) FileAdapter.sizeText(d.size) else "알 수 없음"
        val date = if (d.modified > 0) FileAdapter.dateText(d.modified) else "알 수 없음"
        val where = if (d.isUri) "다른 앱에서 연 파일" else d.id
        AlertDialog.Builder(this)
            .setTitle(d.name)
            .setMessage("형식: ${d.format?.label ?: "알 수 없음"}\n크기: $size\n수정한 날: $date\n위치: $where")
            .setPositiveButton("확인", null)
            .show()
    }

    private fun openDoc(d: DocFile) {
        if (d.isDir || d.isUp) {
            folder = java.io.File(d.id)
            showList()
            return
        }
        val fmt = d.format
        if (fmt == null || !fmt.available) {
            Ui.toast(this, fmt?.developingMessage ?: "지원하지 않는 형식입니다.")
            return
        }
        // 방식 1: 현재 보던 목록 순서 그대로 앞/뒤 파일 연속 이동할 수 있도록 저장
        NavPlaylist.set(lastShown, d)
        val target = if (fmt.isMedia) MediaPlayerActivity::class.java else ViewerActivity::class.java
        val intent = Intent(this, target)
        if (d.isUri) {
            intent.data = Uri.parse(d.id)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            intent.putExtra(if (fmt.isMedia) MediaPlayerActivity.EXTRA_PATH else ViewerActivity.EXTRA_PATH, d.id)
        }
        startActivity(intent)
    }

    private fun openUri(uri: Uri) {
        val mime = try { contentResolver.getType(uri) ?: "" } catch (_: Exception) { "" }
        val isMedia = mime.startsWith("audio/") || mime.startsWith("video/")
        val intent = Intent(this, if (isMedia) MediaPlayerActivity::class.java else ViewerActivity::class.java)
        intent.data = uri
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(intent)
    }

    private fun updateFormatSummary() {
        val tv = findViewById<TextView>(R.id.valFormats) ?: return
        val enabled = Prefs.enabledFormats(this)
        val allCount = DocFormat.entries.size
        tv.text = when {
            enabled.size == allCount -> "전체 (${allCount}개)"
            enabled.isEmpty() -> "선택 안 함"
            enabled.size <= 2 -> enabled.joinToString(", ") { it.label }
            else -> "${enabled.first().label} 외 ${enabled.size - 1}개"
        }
    }

    /** 최초 실행 및 설정에서 호출: All Reader로 연결할 파일 형식(전체 / 개별)을 체크하는 대화창 */
    private fun showFormatSelectDialog(firstRun: Boolean) {
        val formats = DocFormat.entries
        val current = Prefs.enabledFormats(this)
        val checked = BooleanArray(formats.size) { formats[it] in current }
        val d = resources.displayMetrics.density

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (18 * d).toInt()
            setPadding(pad, (10 * d).toInt(), pad, (6 * d).toInt())
        }

        val hint = TextView(this).apply {
            text = "All Reader에서 기본으로 연결해 열 파일 형식을 선택하세요.\n" +
                "체크 해제한 형식은 다른 앱에서 열 때 방해하지 않으며, 설정에서 언제든 바꿀 수 있습니다."
            textSize = 13f
            setTextColor(getColor(R.color.text_sub))
            setPadding(0, 0, 0, (10 * d).toInt())
        }
        container.addView(hint)

        val cbAll = android.widget.CheckBox(this).apply {
            text = "전체 선택 (${formats.size}개 형식)"
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            isChecked = checked.all { it }
        }
        container.addView(cbAll)

        val div = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (1 * d).toInt()
            ).apply {
                topMargin = (4 * d).toInt()
                bottomMargin = (4 * d).toInt()
            }
            setBackgroundColor(getColor(R.color.card_line))
        }
        container.addView(div)

        val itemBoxes = ArrayList<android.widget.CheckBox>(formats.size)
        var syncing = false
        for (i in formats.indices) {
            val fmt = formats[i]
            val extSample = fmt.extensions.take(4).joinToString(", ") { ".$it" }
            val cb = android.widget.CheckBox(this).apply {
                text = "${fmt.label} ($extSample)"
                textSize = 14f
                isChecked = checked[i]
                setOnCheckedChangeListener { _, isChecked ->
                    checked[i] = isChecked
                    if (!syncing) {
                        syncing = true
                        cbAll.isChecked = checked.all { it }
                        syncing = false
                    }
                }
            }
            itemBoxes.add(cb)
            container.addView(cb)
        }

        cbAll.setOnCheckedChangeListener { _, isChecked ->
            if (!syncing) {
                syncing = true
                for (i in formats.indices) {
                    checked[i] = isChecked
                    itemBoxes[i].isChecked = isChecked
                }
                syncing = false
            }
        }

        val scroll = android.widget.ScrollView(this).apply { addView(container) }
        val dlg = AlertDialog.Builder(this)
            .setTitle(if (firstRun) "기본 연결 파일 형식 선택" else "연결할 파일 형식")
            .setView(scroll)
            .setCancelable(!firstRun)
            .setPositiveButton("적용") { _, _ ->
                val selected = formats.indices.filter { checked[it] }.map { formats[it] }.toSet()
                Prefs.setEnabledFormats(this, selected)
                Prefs.setFormatPromptShown(this, true)
                updateFormatSummary()
                Ui.toast(this, "선택한 ${selected.size}개 형식이 연결 설정되었습니다.")
            }
        if (!firstRun) {
            dlg.setNegativeButton("취소", null)
        }
        dlg.show()
    }

    private fun requestAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            legacyPermission.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    private fun showMainMenu(anchor: View) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 1, 0, "파일 선택해서 열기")
        menu.menu.add(0, 2, 1, "목록 새로 고침")
        menu.menu.add(0, 3, 2, "앱 정보")
        menu.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> pickPdf.launch(PICK_TYPES)
                2 -> refresh(true)
                3 -> showAbout()
            }
            true
        }
        menu.show()
    }

    private fun showAbout() {
        AlertDialog.Builder(this)
            .setTitle("All Reader " + (try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "" }))
            .setMessage(
                "PDF · Word · Excel · PPT · HWP · 그림 · 텍스트 보기\n\n" +
                    "이번 버전: 그림을 원본 해상도 그대로 보기(부분 읽기·매끄러운 확대),\n" +
                    "원본 크기 단추, AI 선명하게(휴대폰 안에서 처리, 기본 꺼짐)\n" +
                    "확대 25~5000%\n\n" +
                    "Copyright © 2026 Shinbosung. All Rights Reserved.\n\n" +
                    "사용한 공개 소프트웨어(Apache License 2.0):\n" +
                    "· TensorFlow Lite (Google)\n· ESRGAN 모델(esrgan-tf2, captain-pool)\n\n" +
                    "광고와 인터넷 사용이 없습니다."
            )
            .setPositiveButton("확인", null)
            .show()
    }
}
