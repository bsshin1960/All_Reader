package com.bf.allreader

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.google.android.material.appbar.MaterialToolbar
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 경량 오디오(MP3·M4A·WAV·FLAC·OGG)·동영상(MP4·MKV·MOV·WEBM·AVI) 전용 재생기 (Media3 ExoPlayer).
 * - 기본 진입 시 오디오·동영상 모두 깔끔한 전체 화면으로 재생
 * - 화면을 두 번 톡톡 치면(더블 탭) 재생/중지 버튼·진행 스크롤·상/하단 메뉴 토글
 * - 동영상은 두 손가락 핀치 줌으로 최대 300%(3.0배) 확대 및 드래그 이동 지원
 * - 미지원 구형 코덱이나 기기 사양 한계 시 정중한 사과 안내와 외부 앱 열기 제공
 */
class MediaPlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PATH = "path"
        private val SPEEDS = floatArrayOf(0.5f, 0.8f, 1.0f, 1.25f, 1.5f, 2.0f)
        private const val MIN_VIDEO_ZOOM = 0.5f
        private const val MAX_VIDEO_ZOOM = 10.0f
        private const val MIN_STRETCH_X = 0.5f
        private const val MAX_STRETCH_X = 1.0f
        private const val MIN_STRETCH_Y = 1.0f
        private const val MAX_STRETCH_Y = 2.0f
        private const val AXIS_ANGLE_DEG = 20.0
    }

    private var player: ExoPlayer? = null
    private lateinit var root: View
    private lateinit var topBar: View
    private lateinit var bottomBar: View
    private lateinit var toolbar: MaterialToolbar
    private lateinit var playerView: PlayerView
    private lateinit var audioOverlay: View
    private lateinit var zoomPill: TextView
    private lateinit var errorBox: View
    private lateinit var errorMsg: TextView
    private lateinit var btnSpeed: TextView
    private lateinit var btnRepeat: TextView

    private var filePath: String? = null
    private var contentUri: Uri? = null
    private var displayName: String = "미디어"
    private var isAudio: Boolean = false
    private var fullDisplay: Boolean = true
    private var speedIndex: Int = 2 // 1.0x
    private var repeatOn: Boolean = false
    private var controlsVisible: Boolean = false

    // 비디오 확대(50% ~ 1000%), 가로·세로 독립 변형(50% ~ 200%) 및 드래그 이동 상태
    private var videoZoom: Float = 1.0f
    private var stretchX: Float = 1.0f
    private var stretchY: Float = 1.0f
    private var pinchAxis: Int = 0 // 0: 미정, 1: 가로(±10°), 2: 세로(±10°), 3: 전체 비율 유지
    private var prevSpanX: Float = 1f
    private var prevSpanY: Float = 1f
    private var panX: Float = 0f
    private var panY: Float = 0f
    private var lastTouchX: Float = 0f
    private var lastTouchY: Float = 0f
    private var draggingVideo: Boolean = false

    private val hideZoomPill = Runnable { zoomPill.visibility = View.GONE }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(Ui.wrapFontScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.applyTheme(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_media_player)

        root = findViewById(R.id.mediaRoot)
        topBar = findViewById(R.id.mediaTopBar)
        bottomBar = findViewById(R.id.mediaBottomBar)
        toolbar = findViewById(R.id.mediaToolbar)
        playerView = findViewById(R.id.playerView)
        audioOverlay = findViewById(R.id.audioOverlay)
        zoomPill = findViewById(R.id.mediaZoomPill)
        errorBox = findViewById(R.id.mediaErrorBox)
        errorMsg = findViewById(R.id.mediaErrorMsg)
        btnSpeed = findViewById(R.id.btnMediaSpeed)
        btnRepeat = findViewById(R.id.btnMediaRepeat)

        Ui.setupEdges(this, root, topBar, bottomBar)
        toolbar.setNavigationOnClickListener { finish() }

        if (Prefs.keepOn(this)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        filePath = intent.getStringExtra(EXTRA_PATH)
        contentUri = intent.data
        fullDisplay = Prefs.fullDisplay(this)
        filePath?.let { NavPlaylist.ensureFolderFallback(File(it), mediaOnly = true) }
        displayName = resolveDisplayName()
        toolbar.title = displayName

        val fmt = DocFormat.fromName(displayName)
        val mime = contentUri?.let { contentResolver.getType(it) } ?: ""
        isAudio = fmt == DocFormat.AUDIO || mime.startsWith("audio/")

        if (isAudio) {
            audioOverlay.visibility = View.VISIBLE
            findViewById<TextView>(R.id.audioTitle).text = displayName
        } else {
            // 설정(전체화면=ZOOM 가득 채움 / 일반화면=FIT 원본 전체 표시) 적용
            playerView.resizeMode = if (fullDisplay) AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            else AspectRatioFrameLayout.RESIZE_MODE_FIT
        }

        // 컨트롤러는 더블 탭으로만 열고 닫음
        playerView.controllerShowTimeoutMs = 0
        playerView.controllerAutoShow = false
        playerView.controllerHideOnTouch = false

        setupTouchGestures()

        btnSpeed.text = getString(R.string.media_speed, "1.0")
        btnRepeat.text = getString(R.string.media_repeat_off)
        findViewById<TextView>(R.id.btnMediaExternal).text = getString(R.string.media_external)
        findViewById<TextView>(R.id.btnMediaShare).text = getString(R.string.media_share)

        btnSpeed.setOnClickListener {
            speedIndex = (speedIndex + 1) % SPEEDS.size
            val sp = SPEEDS[speedIndex]
            player?.setPlaybackSpeed(sp)
            val spText = if (sp == sp.toInt().toFloat()) "${sp.toInt()}.0" else "$sp"
            btnSpeed.text = getString(R.string.media_speed, spText)
        }

        btnRepeat.setOnClickListener {
            repeatOn = !repeatOn
            player?.repeatMode = if (repeatOn) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            btnRepeat.text = getString(if (repeatOn) R.string.media_repeat_on else R.string.media_repeat_off)
            btnRepeat.setTextColor(if (repeatOn) 0xFF38BDF8.toInt() else 0xFFCBD5E1.toInt())
        }

        findViewById<View>(R.id.btnMediaExternal).setOnClickListener { openWithExternalApp() }
        findViewById<View>(R.id.btnOpenExternal).setOnClickListener { openWithExternalApp() }
        findViewById<View>(R.id.btnMediaShare).setOnClickListener {
            val f = filePath?.let { File(it) }
            DocShare.share(this, f, contentUri, displayName)
        }

        val recentId = filePath ?: contentUri?.toString()
        if (!recentId.isNullOrEmpty()) {
            FileRepository(this).addRecent(recentId, displayName)
        }

        initPlayer()
        // 기본은 오디오·동영상 모두 깔끔한 전체 화면(컨트롤 숨김)
        setControlsVisible(false)
    }

    private fun setupTouchGestures() {
        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (!controlsVisible) {
                    val p = player ?: return true
                    if (p.isPlaying) {
                        p.pause()
                        showStatusBadge(getString(R.string.media_pause))
                    } else {
                        p.play()
                        showStatusBadge(getString(R.string.media_play))
                    }
                    return true
                }
                return false
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                setControlsVisible(!controlsVisible)
                return true
            }

            override fun onFling(
                e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float
            ): Boolean {
                if ((isAudio || videoZoom <= 1.02f) && abs(velocityX) > abs(velocityY) * 1.3f && abs(velocityX) > 650f) {
                    slideMediaFile(if (velocityX < 0) 1 else -1)
                    return true
                }
                return false
            }
        })

        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                if (isAudio) return false
                if (!Prefs.freeStretch(this@MediaPlayerActivity)) {
                    pinchAxis = 3
                } else {
                    val dx = abs(detector.currentSpanX).toDouble()
                    val dy = abs(detector.currentSpanY).toDouble()
                    val deg = Math.toDegrees(atan2(dy, dx))
                    pinchAxis = when {
                        deg <= AXIS_ANGLE_DEG -> 1 // 수평 ±10° -> 가로만 변형
                        deg >= 90.0 - AXIS_ANGLE_DEG -> 2 // 수직 ±10° -> 세로만 변형
                        else -> 3 // 대각선 -> 기존 전체 비율 유지 확대/축소
                    }
                }
                prevSpanX = max(1f, detector.currentSpanX)
                prevSpanY = max(1f, detector.currentSpanY)
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (isAudio) return false
                when (pinchAxis) {
                    1 -> {
                        val curX = max(1f, detector.currentSpanX)
                        val factor = (curX / prevSpanX).coerceIn(0.85f, 1.15f)
                        prevSpanX = curX
                        stretchX = (stretchX * factor).coerceIn(MIN_STRETCH_X, MAX_STRETCH_X)
                        if (stretchX >= 0.97f) stretchX = 1.0f
                        applyVideoZoomTransform()
                        showStatusBadge("가로 ${(stretchX * 100f).roundToInt()}%")
                    }
                    2 -> {
                        val curY = max(1f, detector.currentSpanY)
                        val factor = (curY / prevSpanY).coerceIn(0.85f, 1.15f)
                        prevSpanY = curY
                        stretchY = (stretchY * factor).coerceIn(MIN_STRETCH_Y, MAX_STRETCH_Y)
                        if (stretchY <= 1.03f) stretchY = 1.0f
                        applyVideoZoomTransform()
                        showStatusBadge("세로 ${(stretchY * 100f).roundToInt()}%")
                    }
                    else -> {
                        videoZoom = (videoZoom * detector.scaleFactor).coerceIn(MIN_VIDEO_ZOOM, MAX_VIDEO_ZOOM)
                        applyVideoZoomTransform()
                        showZoomBadge()
                    }
                }
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                pinchAxis = 0
            }
        })

        playerView.setOnTouchListener { _, ev ->
            if (!isAudio) scaleDetector.onTouchEvent(ev)
            gestureDetector.onTouchEvent(ev)

            if (!isAudio && !scaleDetector.isInProgress) {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        lastTouchX = ev.x
                        lastTouchY = ev.y
                        draggingVideo = videoZoom > 1.02f
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (draggingVideo && videoZoom > 1.02f && ev.pointerCount == 1) {
                            panX += ev.x - lastTouchX
                            panY += ev.y - lastTouchY
                            lastTouchX = ev.x
                            lastTouchY = ev.y
                            applyVideoZoomTransform()
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        draggingVideo = false
                    }
                }
            }
            // 컨트롤이 열려 있으면 PlayerView 내부 탐색 바·버튼 터치도 그대로 통과
            !controlsVisible
        }
    }

    private fun applyVideoZoomTransform() {
        val surface = playerView.videoSurfaceView ?: return
        // AspectRatioFrameLayout(exo_content_frame) 자체를 확대/이동해야
        // 세로 모드에서 가로 영상을 확대할 때 레터박스 경계에 잘리지 않고 상하 전체 화면으로 가득 참
        val target: View = (surface.parent as? ViewGroup)?.takeIf { it !== playerView } ?: surface
        var p = target.parent
        while (p is ViewGroup && p !== playerView) {
            p.clipChildren = false
            p.clipToPadding = false
            p = p.parent
        }

        val sxTotal = videoZoom * stretchX
        val syTotal = videoZoom * stretchY
        if (videoZoom in 0.98f..1.02f) {
            videoZoom = 1.0f
        }
        val viewW = if (playerView.width > 0) playerView.width.toFloat() else target.width.toFloat()
        val viewH = if (playerView.height > 0) playerView.height.toFloat() else target.height.toFloat()
        val maxX = max(0f, (target.width * sxTotal - viewW) / 2f)
        val maxY = max(0f, (target.height * syTotal - viewH) / 2f)
        panX = if (maxX <= 1f) 0f else panX.coerceIn(-maxX, maxX)
        panY = if (maxY <= 1f) 0f else panY.coerceIn(-maxY, maxY)
        target.scaleX = sxTotal
        target.scaleY = syTotal
        target.translationX = panX
        target.translationY = panY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!isAudio) {
            // 가로 ↔ 세로 회전 시 설정(전체화면/일반화면)에 맞춰 기본 상태 + 1:1 원본 비율로 리셋
            fullDisplay = Prefs.fullDisplay(this)
            videoZoom = 1.0f
            stretchX = 1.0f
            stretchY = 1.0f
            panX = 0f
            panY = 0f
            playerView.resizeMode = if (fullDisplay) AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            else AspectRatioFrameLayout.RESIZE_MODE_FIT
            setControlsVisible(false)
            playerView.post { applyVideoZoomTransform() }
        }
    }

    /** 좌/우 스와이프로 앞·뒤 파일 연속 전환 (방식 1: 메인 목록 순서 기준) */
    private fun slideMediaFile(dir: Int) {
        val curId = filePath ?: contentUri?.toString()
        val idx = NavPlaylist.syncIndex(curId)
        if (idx < 0 || NavPlaylist.items.size <= 1) {
            showStatusBadge("다른 파일 없음")
            return
        }
        val next = idx + dir
        if (next !in NavPlaylist.items.indices) {
            showStatusBadge(if (dir > 0) "마지막 파일" else "첫 번째 파일")
            return
        }
        val nextDoc = NavPlaylist.items[next]
        NavPlaylist.index = next
        if (nextDoc.format?.isMedia != true) {
            val i = Intent(this, ViewerActivity::class.java)
            if (nextDoc.isUri) {
                i.data = Uri.parse(nextDoc.id)
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else {
                i.putExtra(ViewerActivity.EXTRA_PATH, nextDoc.id)
            }
            startActivity(i)
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            finish()
            return
        }
        // 미디어 → 미디어: 현재 플레이어에서 깜빡임 없이 즉시 전환
        filePath = if (nextDoc.isUri) null else nextDoc.id
        contentUri = if (nextDoc.isUri) Uri.parse(nextDoc.id) else null
        displayName = nextDoc.name
        toolbar.title = displayName
        val fmt = DocFormat.fromName(displayName)
        isAudio = fmt == DocFormat.AUDIO
        errorBox.visibility = View.GONE
        videoZoom = 1.0f
        stretchX = 1.0f
        stretchY = 1.0f
        panX = 0f
        panY = 0f
        if (isAudio) {
            findViewById<TextView>(R.id.audioTitle).text = displayName
            audioOverlay.visibility = if (!controlsVisible) View.VISIBLE else View.GONE
        } else {
            audioOverlay.visibility = View.GONE
            fullDisplay = Prefs.fullDisplay(this)
            playerView.resizeMode = if (fullDisplay) AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            else AspectRatioFrameLayout.RESIZE_MODE_FIT
            playerView.post { applyVideoZoomTransform() }
        }
        val uri = filePath?.let { Uri.fromFile(File(it)) } ?: contentUri ?: return
        FileRepository(this).addRecent(nextDoc.id, displayName)
        player?.apply {
            setMediaItem(MediaItem.fromUri(uri))
            prepare()
            playWhenReady = true
        }
        showStatusBadge("${next + 1} / ${NavPlaylist.items.size}")
    }

    private fun showZoomBadge() {
        showStatusBadge("${(videoZoom * 100f).roundToInt()}%")
    }

    private fun showStatusBadge(text: String) {
        zoomPill.text = text
        zoomPill.visibility = View.VISIBLE
        zoomPill.removeCallbacks(hideZoomPill)
        zoomPill.postDelayed(hideZoomPill, 900)
    }

    private fun setControlsVisible(show: Boolean) {
        controlsVisible = show
        val v = if (show) View.VISIBLE else View.GONE
        topBar.visibility = v
        bottomBar.visibility = v
        if (isAudio) {
            audioOverlay.visibility =
                if (!show && errorBox.visibility != View.VISIBLE) View.VISIBLE else View.GONE
        }
        if (show) {
            playerView.showController()
        } else {
            playerView.hideController()
        }
        val c = WindowInsetsControllerCompat(window, root)
        if (!show) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun resolveDisplayName(): String {
        filePath?.let { return File(it).name }
        val u = contentUri ?: return "미디어"
        try {
            contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getString(0)
                    if (!n.isNullOrBlank()) return n
                }
            }
        } catch (_: Exception) {
        }
        return u.lastPathSegment?.substringAfterLast('/') ?: "미디어"
    }

    private fun initPlayer() {
        val uri = filePath?.let { Uri.fromFile(File(it)) } ?: contentUri
        if (uri == null) {
            showFriendlyError("열 수 있는 파일 경로를 찾지 못했습니다.")
            return
        }
        try {
            val p = ExoPlayer.Builder(this).build()
            player = p
            playerView.player = p
            p.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    setControlsVisible(true)
                    showFriendlyError(
                        "죄송합니다. 현재 기기에서 지원하지 않는 코덱이거나 파일 형식으로 재생할 수 없습니다.\n" +
                            "아래 버튼을 눌러 휴대폰의 외부 플레이어로 열어보실 수 있습니다."
                    )
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                }
            })
            p.setMediaItem(MediaItem.fromUri(uri))
            p.prepare()
            p.playWhenReady = true
        } catch (t: Throwable) {
            setControlsVisible(true)
            showFriendlyError(
                "죄송합니다. 기기 메모리 또는 코덱 사양 한계로 재생을 시작하지 못했습니다.\n" +
                    "다른 앱을 닫은 뒤 다시 시도하거나 외부 플레이어로 열어 주세요."
            )
        }
    }

    private fun showFriendlyError(msg: String) {
        errorMsg.text = msg
        errorBox.visibility = View.VISIBLE
        audioOverlay.visibility = View.GONE
    }

    private fun openWithExternalApp() {
        try {
            val uri = if (filePath != null) {
                FileProvider.getUriForFile(this, "$packageName.files", File(filePath!!))
            } else {
                contentUri
            } ?: return
            val mime = if (isAudio) "audio/*" else "video/*"
            val i = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(i, "외부 플레이어로 열기"))
        } catch (_: Exception) {
            Ui.toast(this, "열 수 있는 외부 플레이어 앱을 찾지 못했습니다.")
        }
    }

    override fun onPause() {
        super.onPause()
        if (!isAudio) player?.pause()
    }

    override fun onDestroy() {
        zoomPill.removeCallbacks(hideZoomPill)
        player?.release()
        player = null
        super.onDestroy()
    }
}
