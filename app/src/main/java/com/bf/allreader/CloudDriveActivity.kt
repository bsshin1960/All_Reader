package com.bf.allreader

import android.accounts.Account
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.UserRecoverableAuthException
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.material.appbar.MaterialToolbar
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * 앱 내 전용 Google Drive 탐색기 (방안 A: Google 공식 OAuth 2.0 로그인 + Drive REST API v3).
 * Google Cloud Console 미등록 상태에서도 시스템 클라우드 열기(방안 B)로 즉시 전환할 수 있다.
 */
@Suppress("DEPRECATION")
class CloudDriveActivity : AppCompatActivity() {

    companion object {
        private const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.readonly"
        private const val MIME_FOLDER = "application/vnd.google-apps.folder"
        private const val MIME_GDOC = "application/vnd.google-apps.document"
        private const val MIME_GSHEET = "application/vnd.google-apps.spreadsheet"
        private const val MIME_GSLIDE = "application/vnd.google-apps.presentation"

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
    }

    private data class DriveEntry(
        val id: String,
        val name: String,
        val mimeType: String,
        val size: Long,
        val modifiedTime: String
    ) {
        val isFolder: Boolean get() = mimeType == MIME_FOLDER
        val isGoogleWorkspaceDoc: Boolean
            get() = mimeType == MIME_GDOC || mimeType == MIME_GSHEET || mimeType == MIME_GSLIDE
    }

    private lateinit var signInClient: GoogleSignInClient
    private lateinit var accountText: TextView
    private lateinit var btnRefresh: View
    private lateinit var btnSignOut: View
    private lateinit var pathBar: View
    private lateinit var pathText: TextView
    private lateinit var btnUp: View
    private lateinit var signInBox: View
    private lateinit var listView: RecyclerView
    private lateinit var emptyView: TextView
    private lateinit var loadingBox: View
    private lateinit var loadingText: TextView

    private val folderStack = ArrayList<Pair<String, String>>() // (folderId, displayName)
    private var signedInAccount: GoogleSignInAccount? = null
    private lateinit var driveAdapter: DriveAdapter

    private val signInLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val task = GoogleSignIn.getSignedInAccountFromIntent(res.data)
            try {
                val acc = task.getResult(ApiException::class.java)
                onSignedIn(acc)
            } catch (e: ApiException) {
                setLoading(false)
                if (e.statusCode == 10) {
                    showOAuthSetupGuide()
                } else if (e.statusCode == 12501) {
                    Ui.toast(this, "Google 로그인이 취소되었습니다.")
                } else {
                    Ui.toast(this, "Google 로그인 실패 (코드 ${e.statusCode})")
                }
            }
        }

    private val authRecoverLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode == RESULT_OK) {
                loadCurrentFolder()
            } else {
                setLoading(false)
                Ui.toast(this, "Google Drive 읽기 권한이 필요합니다.")
            }
        }

    private val systemCloudPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {
                }
                val i = Intent(this, ViewerActivity::class.java).apply {
                    action = Intent.ACTION_VIEW
                    data = uri
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(i)
            }
        }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(Ui.wrapFontScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.applyTheme(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_cloud_drive)

        val toolbar = findViewById<MaterialToolbar>(R.id.cloudToolbar)
        toolbar.setNavigationOnClickListener { finish() }

        accountText = findViewById(R.id.cloudAccountText)
        btnRefresh = findViewById(R.id.btnCloudRefresh)
        btnSignOut = findViewById(R.id.btnCloudSignOut)
        pathBar = findViewById(R.id.cloudPathBar)
        pathText = findViewById(R.id.cloudPathText)
        btnUp = findViewById(R.id.btnCloudUp)
        signInBox = findViewById(R.id.cloudSignInBox)
        listView = findViewById(R.id.cloudList)
        emptyView = findViewById(R.id.cloudEmpty)
        loadingBox = findViewById(R.id.cloudLoading)
        loadingText = findViewById(R.id.cloudLoadingText)

        driveAdapter = DriveAdapter { entry -> onEntryClick(entry) }
        listView.layoutManager = LinearLayoutManager(this)
        listView.adapter = driveAdapter

        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope(DRIVE_SCOPE))
            .build()
        signInClient = GoogleSignIn.getClient(this, gso)

        findViewById<View>(R.id.btnGoogleSignIn).setOnClickListener {
            setLoading(true, "Google 로그인 중...")
            signInLauncher.launch(signInClient.signInIntent)
        }
        findViewById<View>(R.id.btnFallbackSystemCloud).setOnClickListener {
            systemCloudPicker.launch(PICK_TYPES)
        }
        btnRefresh.setOnClickListener { loadCurrentFolder() }
        btnSignOut.setOnClickListener { signOut() }
        btnUp.setOnClickListener { navigateUp() }

        val last = GoogleSignIn.getLastSignedInAccount(this)
        if (last != null && GoogleSignIn.hasPermissions(last, Scope(DRIVE_SCOPE))) {
            onSignedIn(last)
        } else {
            showSignedOutUi()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (folderStack.size > 1) {
            navigateUp()
        } else {
            super.onBackPressed()
        }
    }

    private fun onSignedIn(account: GoogleSignInAccount) {
        signedInAccount = account
        accountText.text = account.email ?: account.displayName ?: "Google 계정 연결됨"
        btnRefresh.visibility = View.VISIBLE
        btnSignOut.visibility = View.VISIBLE
        signInBox.visibility = View.GONE
        pathBar.visibility = View.VISIBLE
        listView.visibility = View.VISIBLE

        folderStack.clear()
        folderStack.add("root" to "내 드라이브")
        updatePathBar()
        loadCurrentFolder()
    }

    private fun showSignedOutUi() {
        signedInAccount = null
        accountText.text = "연결된 계정 없음"
        btnRefresh.visibility = View.GONE
        btnSignOut.visibility = View.GONE
        pathBar.visibility = View.GONE
        listView.visibility = View.GONE
        emptyView.visibility = View.GONE
        signInBox.visibility = View.VISIBLE
        setLoading(false)
    }

    private fun signOut() {
        signInClient.signOut().addOnCompleteListener {
            showSignedOutUi()
            Ui.toast(this, "Google 계정 연결을 해제했습니다.")
        }
    }

    private fun updatePathBar() {
        pathText.text = folderStack.joinToString(" / ") { it.second }
        btnUp.visibility = if (folderStack.size > 1) View.VISIBLE else View.GONE
    }

    private fun navigateUp() {
        if (folderStack.size > 1) {
            folderStack.removeAt(folderStack.lastIndex)
            updatePathBar()
            loadCurrentFolder()
        }
    }

    private fun setLoading(show: Boolean, msg: String = "불러오는 중...") {
        loadingText.text = msg
        loadingBox.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun loadCurrentFolder() {
        val acc = signedInAccount?.account ?: run {
            showSignedOutUi()
            return
        }
        val folderId = folderStack.lastOrNull()?.first ?: "root"
        setLoading(true, "드라이브 목록 불러오는 중...")
        Thread {
            try {
                val token = GoogleAuthUtil.getToken(this, acc, "oauth2:$DRIVE_SCOPE")
                val entries = fetchFolderEntries(token, folderId)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    setLoading(false)
                    driveAdapter.submit(entries)
                    emptyView.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
                }
            } catch (e: UserRecoverableAuthException) {
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    val intent = e.intent
                    if (intent != null) authRecoverLauncher.launch(intent)
                    else {
                        setLoading(false)
                        Ui.toast(this, "Google Drive 접근 권한을 확인해 주세요.")
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    setLoading(false)
                    Ui.toast(this, "목록 불러오기 실패: ${e.message ?: "네트워크 오류"}")
                }
            }
        }.start()
    }

    private fun fetchFolderEntries(token: String, folderId: String): List<DriveEntry> {
        val q = "'$folderId' in parents and trashed = false"
        val urlStr = "https://www.googleapis.com/drive/v3/files" +
            "?q=${URLEncoder.encode(q, "UTF-8")}" +
            "&fields=${URLEncoder.encode("files(id,name,mimeType,size,modifiedTime)", "UTF-8")}" +
            "&orderBy=${URLEncoder.encode("folder,name", "UTF-8")}" +
            "&pageSize=200"
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
            connectTimeout = 15000
            readTimeout = 20000
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                throw RuntimeException("HTTP $code")
            }
            val arr = JSONObject(body).optJSONArray("files") ?: return emptyList()
            val out = ArrayList<DriveEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val entry = DriveEntry(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    mimeType = o.optString("mimeType"),
                    size = o.optString("size", "0").toLongOrNull() ?: 0L,
                    modifiedTime = o.optString("modifiedTime", "")
                )
                if (entry.isFolder || entry.isGoogleWorkspaceDoc || DocFormat.fromName(entry.name) != null) {
                    out.add(entry)
                }
            }
            return out
        } finally {
            conn.disconnect()
        }
    }

    private fun onEntryClick(entry: DriveEntry) {
        if (entry.isFolder) {
            folderStack.add(entry.id to entry.name)
            updatePathBar()
            loadCurrentFolder()
            return
        }
        downloadAndOpen(entry)
    }

    private fun downloadAndOpen(entry: DriveEntry) {
        val acc: Account = signedInAccount?.account ?: return
        setLoading(true, "'${entry.name}' 내려받는 중...")
        Thread {
            try {
                val token = GoogleAuthUtil.getToken(this, acc, "oauth2:$DRIVE_SCOPE")
                val cacheDir = File(cacheDir, "cloud_drive").apply { mkdirs() }
                val safeName = entry.name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                val outName = if (entry.isGoogleWorkspaceDoc) {
                    if (safeName.endsWith(".pdf", true)) safeName else "$safeName.pdf"
                } else {
                    safeName
                }
                val dst = File(cacheDir, "${entry.id.take(12)}_$outName")

                val downloadUrl = if (entry.isGoogleWorkspaceDoc) {
                    "https://www.googleapis.com/drive/v3/files/${entry.id}/export?mimeType=application/pdf"
                } else {
                    "https://www.googleapis.com/drive/v3/files/${entry.id}?alt=media"
                }
                val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Authorization", "Bearer $token")
                    connectTimeout = 15000
                    readTimeout = 60000
                }
                try {
                    val code = conn.responseCode
                    if (code !in 200..299) throw RuntimeException("다운로드 오류 (HTTP $code)")
                    conn.inputStream.use { input ->
                        FileOutputStream(dst).use { output ->
                            input.copyTo(output, 16384)
                        }
                    }
                } finally {
                    conn.disconnect()
                }

                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    setLoading(false)
                    val fmt = DocFormat.fromName(dst.name)
                    if (fmt?.isMedia == true) {
                        val i = Intent(this, MediaPlayerActivity::class.java)
                        i.putExtra(MediaPlayerActivity.EXTRA_PATH, dst.absolutePath)
                        startActivity(i)
                    } else {
                        val i = Intent(this, ViewerActivity::class.java)
                        i.putExtra(ViewerActivity.EXTRA_PATH, dst.absolutePath)
                        startActivity(i)
                    }
                }
            } catch (e: UserRecoverableAuthException) {
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    val intent = e.intent
                    if (intent != null) authRecoverLauncher.launch(intent) else setLoading(false)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    setLoading(false)
                    Ui.toast(this, "파일 열기 실패: ${e.message ?: "네트워크 오류"}")
                }
            }
        }.start()
    }

    /** Google Cloud Console에 Android OAuth 클라이언트 미등록 시 안내 다이얼로그 */
    private fun showOAuthSetupGuide() {
        val sha1 = currentAppSha1()
        val msg = buildString {
            append("전용 Google 로그인을 사용하려면 Google Cloud Console에서 이 앱을 1회 등록해야 합니다.\n\n")
            append("• 패키지 이름: ${packageName}\n")
            append("• SHA-1 지문:\n$sha1\n\n")
            append("지금 바로 Google Drive 파일을 열고 싶으시면 아래 '시스템 클라우드 열기'를 사용하실 수 있습니다.")
        }
        AlertDialog.Builder(this)
            .setTitle("Google Cloud 설정 안내")
            .setMessage(msg)
            .setPositiveButton("시스템 클라우드 열기") { _, _ -> systemCloudPicker.launch(PICK_TYPES) }
            .setNeutralButton("SHA-1 복사") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("SHA-1", sha1))
                Ui.toast(this, "SHA-1 지문을 복사했습니다.")
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun currentAppSha1(): String {
        return try {
            val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val pi = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                pi.signingInfo?.apkContentsSigners
            } else {
                val pi = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                pi.signatures
            }
            val cert = sigs?.firstOrNull()?.toByteArray() ?: return "(확인 불가)"
            val digest = MessageDigest.getInstance("SHA-1").digest(cert)
            digest.joinToString(":") { "%02X".format(it) }
        } catch (_: Exception) {
            "(확인 불가)"
        }
    }

    private class DriveAdapter(
        private val onClick: (DriveEntry) -> Unit
    ) : RecyclerView.Adapter<DriveAdapter.Holder>() {

        private val items = ArrayList<DriveEntry>()
        private val isoIn = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        private val dateOut = SimpleDateFormat("yyyy.MM.dd", Locale.getDefault())

        fun submit(newItems: List<DriveEntry>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val badge: TextView = v.findViewById(android.R.id.icon1)
            val title: TextView = v.findViewById(android.R.id.text1)
            val sub: TextView = v.findViewById(android.R.id.text2)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val d = parent.resources.displayMetrics.density
            val row = android.widget.LinearLayout(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
                val outVal = android.util.TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackground, outVal, true)
                setBackgroundResource(outVal.resourceId)
            }
            val badge = TextView(parent.context).apply {
                id = android.R.id.icon1
                layoutParams = android.widget.LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt())
                gravity = android.view.Gravity.CENTER
                textSize = 11f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(0xFFFFFFFF.toInt())
            }
            val col = android.widget.LinearLayout(parent.context).apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = (12 * d).toInt()
                }
                orientation = android.widget.LinearLayout.VERTICAL
            }
            val title = TextView(parent.context).apply {
                id = android.R.id.text1
                textSize = 15f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(parent.context.getColor(R.color.ink))
            }
            val sub = TextView(parent.context).apply {
                id = android.R.id.text2
                textSize = 12f
                maxLines = 1
                setTextColor(parent.context.getColor(R.color.text_sub))
            }
            col.addView(title)
            col.addView(sub)
            row.addView(badge)
            row.addView(col)
            return Holder(row)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val e = items[position]
            val d = holder.itemView.resources.displayMetrics.density
            val bg = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 8 * d
            }
            if (e.isFolder) {
                bg.setColor(0xFFF59E0B.toInt())
                holder.badge.text = "폴더"
            } else if (e.isGoogleWorkspaceDoc) {
                bg.setColor(0xFF4285F4.toInt())
                holder.badge.text = when (e.mimeType) {
                    MIME_GDOC -> "문서"
                    MIME_GSHEET -> "시트"
                    else -> "슬라이드"
                }
            } else {
                val fmt = DocFormat.fromName(e.name)
                bg.setColor(fmt?.color ?: 0xFF607D8B.toInt())
                holder.badge.text = fmt?.badge ?: "DOC"
            }
            holder.badge.background = bg
            holder.title.text = e.name

            val dateStr = try {
                if (e.modifiedTime.length >= 19) dateOut.format(isoIn.parse(e.modifiedTime.substring(0, 19))!!)
                else ""
            } catch (_: Exception) {
                ""
            }
            holder.sub.text = if (e.isFolder) {
                if (dateStr.isNotEmpty()) "폴더 · $dateStr" else "폴더"
            } else {
                val sizeStr = if (e.size > 0) formatBytes(e.size) else if (e.isGoogleWorkspaceDoc) "Google 문서 (PDF 변환)" else ""
                listOf(sizeStr, dateStr).filter { it.isNotEmpty() }.joinToString(" · ")
            }
            holder.itemView.setOnClickListener { onClick(e) }
        }

        private fun formatBytes(b: Long): String = when {
            b >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0))
            b >= 1024L -> "${b / 1024L} KB"
            else -> "${b} B"
        }
    }
}
