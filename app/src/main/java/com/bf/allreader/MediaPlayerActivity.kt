package com.bf.allreader

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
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
import androidx.media3.ui.PlayerView
import com.google.android.material.appbar.MaterialToolbar
import java.io.File

/**
 * 경량 오디오(MP3·M4A·WAV·FLAC·OGG)·동영상(MP4·MKV·MOV·WEBM·AVI) 전용 재생기 (Media3 ExoPlayer).
 * 미지원 구형 코덱(예: 구형 AVI)이나 기기 사양 한계 시 정중한 사과 안내와 외부 앱 열기를 제공한다.
 */
class MediaPlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PATH = "path"
        private val SPEEDS = floatArrayOf(0.5f, 0.8f, 1.0f, 1.25f, 1.5f, 2.0f)
    }

    private var player: ExoPlayer? = null
    private lateinit var root: View
    private lateinit var topBar: View
    private lateinit var bottomBar: View
    private lateinit var toolbar: MaterialToolbar
    private lateinit var playerView: PlayerView
    private lateinit var audioOverlay: View
    private lateinit var errorBox: View
    private lateinit var errorMsg: TextView
    private lateinit var btnSpeed: TextView
    private lateinit var btnRepeat: TextView

    private var filePath: String? = null
    private var contentUri: Uri? = null
    private var displayName: String = "미디어"
    private var isAudio: Boolean = false
    private var speedIndex: Int = 2 // 1.0x
    private var repeatOn: Boolean = false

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
        displayName = resolveDisplayName()
        toolbar.title = displayName

        val fmt = DocFormat.fromName(displayName)
        val mime = contentUri?.let { contentResolver.getType(it) } ?: ""
        isAudio = fmt == DocFormat.AUDIO || mime.startsWith("audio/")

        if (isAudio) {
            audioOverlay.visibility = View.VISIBLE
            findViewById<TextView>(R.id.audioBadge).text =
                displayName.substringAfterLast('.', "AUD").uppercase().take(4)
            findViewById<TextView>(R.id.audioTitle).text = displayName
            findViewById<TextView>(R.id.audioSub).text = "오디오 재생 중"
            playerView.controllerShowTimeoutMs = 0
            playerView.controllerHideOnTouch = false
        }

        btnSpeed.setOnClickListener {
            speedIndex = (speedIndex + 1) % SPEEDS.size
            val sp = SPEEDS[speedIndex]
            player?.setPlaybackSpeed(sp)
            btnSpeed.text = "속도 ${if (sp == sp.toInt().toFloat()) "${sp.toInt()}.0" else sp}배"
        }

        btnRepeat.setOnClickListener {
            repeatOn = !repeatOn
            player?.repeatMode = if (repeatOn) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            btnRepeat.text = if (repeatOn) "반복 켬" else "반복 끔"
            btnRepeat.setTextColor(if (repeatOn) 0xFF38BDF8.toInt() else 0xFFCBD5E1.toInt())
        }

        findViewById<View>(R.id.btnMediaExternal).setOnClickListener { openWithExternalApp() }
        findViewById<View>(R.id.btnOpenExternal).setOnClickListener { openWithExternalApp() }
        findViewById<View>(R.id.btnMediaShare).setOnClickListener {
            val f = filePath?.let { File(it) }
            DocShare.share(this, f, contentUri, displayName)
        }

        // 최근 문서 기록
        val recentId = filePath ?: contentUri?.toString()
        if (!recentId.isNullOrEmpty()) {
            FileRepository(this).addRecent(recentId, displayName)
        }

        initPlayer()
        applyOrientationUi(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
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
                    showFriendlyError(
                        "죄송합니다. 현재 기기에서 지원하지 않는 코덱이거나 파일 형식으로 재생할 수 없습니다.\n" +
                            "아래 버튼을 눌러 휴대폰의 외부 플레이어로 열어보실 수 있습니다."
                    )
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isAudio) {
                        findViewById<TextView>(R.id.audioSub).text =
                            if (isPlaying) "오디오 재생 중" else "일시 정지됨"
                    }
                }
            })
            p.setMediaItem(MediaItem.fromUri(uri))
            p.prepare()
            p.playWhenReady = true
        } catch (t: Throwable) {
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

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyOrientationUi(newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE)
    }

    private fun applyOrientationUi(land: Boolean) {
        if (isAudio) return
        val full = land
        topBar.visibility = if (full) View.GONE else View.VISIBLE
        bottomBar.visibility = if (full) View.GONE else View.VISIBLE
        val c = WindowInsetsControllerCompat(window, root)
        if (full) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onPause() {
        super.onPause()
        if (!isAudio) player?.pause()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }
}
