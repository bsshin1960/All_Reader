package com.bf.allreader

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 파일 저장소: 휴대폰 안 문서 찾기, 최근 연 파일, 즐겨찾기. */
class FileRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences("allviewer", Context.MODE_PRIVATE)

    fun hasStorageAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }

    private fun cacheFile(): File = File(context.cacheDir, "doc_index_v2.tsv")

    /** 디스크 캐시에 저장된 문서 목록을 빠르게 불러온다(앱 재실행 시 0.1초 즉시 표시용). */
    fun loadCachedDocuments(): List<DocFile> {
        val f = cacheFile()
        if (!f.isFile) return emptyList()
        return try {
            val out = ArrayList<DocFile>()
            f.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val parts = line.split('\t')
                    if (parts.size < 5) continue
                    val fmt = DocFormat.entries.firstOrNull { it.name == parts[4] } ?: continue
                    val size = parts[2].toLongOrNull() ?: 0L
                    val mod = parts[3].toLongOrNull() ?: 0L
                    out.add(DocFile(parts[0], parts[1], size, mod, fmt))
                }
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** 스캔 결과를 디스크 캐시에 원자적으로 저장한다. */
    fun saveCachedDocuments(docs: List<DocFile>) {
        try {
            File(context.cacheDir, "doc_index_v1.tsv").delete()
            val tmp = File(context.cacheDir, "doc_index_v2.tsv.tmp")
            tmp.bufferedWriter(Charsets.UTF_8).use { w ->
                for (d in docs) {
                    val fmt = d.format ?: continue
                    if (d.isDir || d.isUp || d.id.contains('\t') || d.id.contains('\n')) continue
                    val safeName = d.name.replace('\t', ' ').replace('\n', ' ')
                    w.write("${d.id}\t$safeName\t${d.size}\t${d.modified}\t${fmt.name}\n")
                }
            }
            val dst = cacheFile()
            if (dst.exists()) dst.delete()
            tmp.renameTo(dst)
        } catch (_: Exception) {
        }
    }

    companion object {
        /** 통화 녹음·음성 메모·시스템 알림음 폴더 자동 제외(영문·한글 포함, 초기 로딩 속도 및 목록 깔끔함 유지) */
        private val EXCLUDED_AUDIO_SEGMENTS = listOf(
            "/call/", "/call recordings/", "/callrecordings/",
            "/voice/", "/voice recorder/", "/voicerecorder/",
            "/recordings/", "/record/", "/sounds/",
            "/ringtones/", "/notifications/", "/alarms/", "/calllog/",
            "통화", "녹음", "음성"
        )

        private val EXCLUDED_DIR_NAMES = setOf(
            "android", "call", "call recordings", "callrecordings",
            "voice", "voice recorder", "voicerecorder",
            "recordings", "record", "sounds",
            "ringtones", "notifications", "alarms", "calllog"
        )

        fun isExcludedAudioPath(path: String): Boolean {
            val low = path.replace('\\', '/').lowercase()
            return EXCLUDED_AUDIO_SEGMENTS.any { low.contains(it) }
        }

        private fun isExcludedDir(dir: File): Boolean {
            val n = dir.name.lowercase()
            if (n.startsWith(".")) return true
            if (n in EXCLUDED_DIR_NAMES) return true
            return n.contains("통화") || n.contains("녹음") || n.contains("call") && n.contains("rec")
        }
    }

    /**
     * 2단계 고속 스캔:
     * 1단계 — 문서(PDF·Word·PPT·Excel·HWP·TXT)를 먼저 빠르게 찾아 onPartial 로 즉시 표시
     * 2단계 — 이미지(IMG) 및 오디오/동영상(A/V, 통화 녹음 폴더 통째 제외)을 합쳐 전체 목록을 완성하고 디스크 캐시에 저장
     */
    fun scanDocumentsProgressive(onPartial: ((List<DocFile>) -> Unit)? = null): List<DocFile> {
        val result = LinkedHashMap<String, DocFile>()
        val docExts = DocFormat.entries.filter { it != DocFormat.IMG && !it.isMedia }.flatMap { it.extensions }
        val imgExts = DocFormat.IMG.extensions

        // 1단계: 문서 파일만 먼저 빠르게 조회 (사진·영상 수만 건을 기다리지 않음)
        try {
            queryMediaStore(result, docExts)
        } catch (_: Exception) {
        }
        for (d in listOf(Environment.DIRECTORY_DOWNLOADS, Environment.DIRECTORY_DOCUMENTS)) {
            try {
                walk(Environment.getExternalStoragePublicDirectory(d), 3, result)
            } catch (_: Exception) {
            }
        }
        if (onPartial != null && result.isNotEmpty()) {
            onPartial(result.values.sortedByDescending { it.modified })
        }

        // 2단계: 이미지(MediaStore) + 오디오/동영상(Android 13+ MediaStore 누락 대비 직접 폴더 탐색, 통화 녹음 폴더 제외)
        try {
            queryMediaStore(result, imgExts)
        } catch (_: Exception) {
        }
        try {
            walkAvOnly(Environment.getExternalStorageDirectory(), 0, result)
        } catch (_: Exception) {
        }
        if (result.isEmpty()) {
            try {
                walk(Environment.getExternalStorageDirectory(), 0, result)
            } catch (_: Exception) {
            }
        }
        val finalDocs = result.values.sortedByDescending { it.modified }
        saveCachedDocuments(finalDocs)
        return finalDocs
    }

    /** 오디오/동영상 전용 초고속 스캔(통화 녹음·음성·Android 폴더는 진입 전 통째로 건너뜀) */
    private fun walkAvOnly(dir: File, depth: Int, out: MutableMap<String, DocFile>) {
        if (depth > 6) return
        val files = dir.listFiles() ?: return
        for (f in files) {
            if (f.name.startsWith(".")) continue
            if (f.isDirectory) {
                if (isExcludedDir(f)) continue
                walkAvOnly(f, depth + 1, out)
            } else {
                val fmt = DocFormat.fromName(f.name) ?: continue
                if (!fmt.isMedia) continue
                val path = f.absolutePath
                if (fmt == DocFormat.AUDIO && isExcludedAudioPath(path)) continue
                val len = f.length()
                if (len <= 0L) continue
                out[path] = DocFile(path, f.name, len, f.lastModified(), fmt)
            }
        }
    }

    fun scanDocuments(): List<DocFile> = scanDocumentsProgressive(null)

    @Suppress("DEPRECATION")
    private fun queryMediaStore(out: MutableMap<String, DocFile>, exts: List<String>) {
        if (exts.isEmpty()) return
        val uri = MediaStore.Files.getContentUri("external")
        val dataCol = MediaStore.Files.FileColumns.DATA
        val sizeCol = MediaStore.Files.FileColumns.SIZE
        val modCol = MediaStore.Files.FileColumns.DATE_MODIFIED
        val extCond = exts.joinToString(" OR ") { "$dataCol LIKE ?" }
        val selection = "$sizeCol > 0 AND ($extCond)"
        val args = exts.map { "%.$it" }.toTypedArray()
        context.contentResolver.query(
            uri,
            arrayOf(dataCol, sizeCol, modCol),
            selection,
            args,
            "$modCol DESC"
        )?.use { c ->
            val iData = c.getColumnIndexOrThrow(dataCol)
            val iSize = c.getColumnIndexOrThrow(sizeCol)
            val iMod = c.getColumnIndexOrThrow(modCol)
            while (c.moveToNext()) {
                val path = c.getString(iData) ?: continue
                if (path.isEmpty() || out.containsKey(path)) continue
                val name = path.substringAfterLast('/')
                if (name.startsWith(".")) continue
                val fmt = DocFormat.fromName(name) ?: continue
                if (fmt == DocFormat.AUDIO && isExcludedAudioPath(path)) continue
                out[path] = DocFile(path, name, c.getLong(iSize), c.getLong(iMod) * 1000L, fmt)
            }
        }
    }

    private fun walk(dir: File, depth: Int, out: MutableMap<String, DocFile>) {
        if (depth > 8) return
        val files = dir.listFiles() ?: return
        for (f in files) {
            if (f.name.startsWith(".")) continue
            if (f.isDirectory) {
                if (depth == 0 && f.name == "Android") continue
                walk(f, depth + 1, out)
            } else {
                val fmt = DocFormat.fromName(f.name) ?: continue
                if (fmt == DocFormat.AUDIO && isExcludedAudioPath(f.absolutePath)) continue
                out[f.absolutePath] = DocFile(f.absolutePath, f.name, f.length(), f.lastModified(), fmt)
            }
        }
    }

    // ---------- 최근 연 파일 ----------
    private fun rawRecents(): JSONArray =
        try {
            JSONArray(prefs.getString("recents", "[]"))
        } catch (e: Exception) {
            JSONArray()
        }

    fun recents(): List<DocFile> {
        val arr = rawRecents()
        val list = ArrayList<DocFile>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            val name = o.optString("name")
            val time = o.optLong("time")
            if (id.isEmpty()) continue
            if (id.startsWith("content://")) {
                list.add(DocFile(id, name, -1L, time, DocFormat.fromName(name)))
            } else {
                val f = File(id)
                if (!f.exists()) continue
                list.add(DocFile(id, name, f.length(), time, DocFormat.fromName(name)))
            }
        }
        return list
    }

    fun addRecent(id: String, name: String) {
        val old = rawRecents()
        val arr = JSONArray()
        arr.put(JSONObject().put("id", id).put("name", name).put("time", System.currentTimeMillis()))
        for (i in 0 until old.length()) {
            val o = old.optJSONObject(i) ?: continue
            if (o.optString("id") == id) continue
            if (arr.length() >= 30) break
            arr.put(o)
        }
        prefs.edit().putString("recents", arr.toString()).apply()
        RecentWidget.updateAll(context)
    }

    fun clearRecents() {
        prefs.edit().putString("recents", "[]").apply()
        RecentWidget.updateAll(context)
    }

    // ---------- 즐겨찾기 ----------
    fun favorites(): Set<String> = prefs.getStringSet("favorites", emptySet())?.toSet() ?: emptySet()

    fun isFavorite(id: String): Boolean = favorites().contains(id)

    fun toggleFavorite(id: String): Boolean {
        val set = favorites().toMutableSet()
        val nowFav = if (set.remove(id)) false else {
            set.add(id); true
        }
        prefs.edit().putStringSet("favorites", set).apply()
        return nowFav
    }

    fun favoriteDocs(all: List<DocFile>): List<DocFile> {
        val favs = favorites()
        val byId = HashMap<String, DocFile>()
        for (d in recents()) byId[d.id] = d
        for (d in all) byId[d.id] = d
        val list = ArrayList<DocFile>()
        for (id in favs) {
            val known = byId[id]
            if (known != null) {
                list.add(known)
            } else if (!id.startsWith("content://")) {
                val f = File(id)
                if (f.exists()) list.add(DocFile(id, f.name, f.length(), f.lastModified(), DocFormat.fromName(f.name)))
            }
        }
        return list.sortedByDescending { it.modified }
    }
}
