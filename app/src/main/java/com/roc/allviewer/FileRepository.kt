package com.roc.allviewer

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

    fun scanDocuments(): List<DocFile> {
        val result = LinkedHashMap<String, DocFile>()
        try {
            queryMediaStore(result)
        } catch (e: Exception) {
            // 미디어 저장소 조회 실패 시 폴더를 직접 찾는다.
        }
        if (result.isEmpty()) {
            try {
                walk(Environment.getExternalStorageDirectory(), 0, result)
            } catch (e: Exception) {
            }
        } else {
            // 미디어 저장소에 아직 등록되지 않은 새 파일(방금 받은 파일 등)도 찾도록
            // 자주 쓰는 폴더(다운로드·문서)는 직접 한 번 더 살펴본다.
            for (d in listOf(Environment.DIRECTORY_DOWNLOADS, Environment.DIRECTORY_DOCUMENTS)) {
                try {
                    walk(Environment.getExternalStoragePublicDirectory(d), 3, result)
                } catch (e: Exception) {
                }
            }
        }
        return result.values.sortedByDescending { it.modified }
    }

    @Suppress("DEPRECATION")
    private fun queryMediaStore(out: MutableMap<String, DocFile>) {
        val uri = MediaStore.Files.getContentUri("external")
        val dataCol = MediaStore.Files.FileColumns.DATA
        val sizeCol = MediaStore.Files.FileColumns.SIZE
        val modCol = MediaStore.Files.FileColumns.DATE_MODIFIED
        val exts = DocFormat.allExtensions
        val selection = exts.joinToString(" OR ") { "$dataCol LIKE ?" }
        val args = exts.map { "%.$it" }.toTypedArray()
        context.contentResolver.query(uri, arrayOf(dataCol, sizeCol, modCol), selection, args, null)
            ?.use { c ->
                val iData = c.getColumnIndexOrThrow(dataCol)
                val iSize = c.getColumnIndexOrThrow(sizeCol)
                val iMod = c.getColumnIndexOrThrow(modCol)
                while (c.moveToNext()) {
                    val path = c.getString(iData) ?: continue
                    val f = File(path)
                    if (!f.isFile) continue
                    val fmt = DocFormat.fromName(f.name) ?: continue
                    out[path] = DocFile(path, f.name, c.getLong(iSize), c.getLong(iMod) * 1000L, fmt)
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
