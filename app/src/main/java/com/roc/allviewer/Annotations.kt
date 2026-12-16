package com.roc.allviewer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** 펜·형광펜 한 획(쪽 좌표: 점, 왼쪽 위 원점) */
class Stroke(val page: Int, val highlight: Boolean, val color: Int, val width: Float, val pts: FloatArray)

/** 메모 한 개(쪽 좌표) */
class Memo(val page: Int, val x: Float, val y: Float, var text: String)

/**
 * 문서별 형광펜·펜·메모 저장소.
 * 원본 파일은 바꾸지 않고, 앱 안(files/annot)에 문서별 파일로 따로 저장한다.
 */
class AnnotStore private constructor(private val file: File) {
    val strokes = ArrayList<Stroke>()
    val memos = ArrayList<Memo>()
    /** 되돌리기용: 마지막에 더한 것 */
    private val history = ArrayList<Any>()

    val isEmpty: Boolean get() = strokes.isEmpty() && memos.isEmpty()
    val count: Int get() = strokes.size + memos.size

    fun add(s: Stroke) { strokes.add(s); history.add(s); save() }
    fun add(m: Memo) { memos.add(m); history.add(m); save() }

    fun remove(o: Any) {
        if (o is Stroke) strokes.remove(o) else if (o is Memo) memos.remove(o)
        history.remove(o)
        save()
    }

    /** 마지막으로 더한 것 지우기. 지울 것이 없으면 false */
    fun undo(): Boolean {
        val last = history.removeLastOrNull() ?: return false
        if (last is Stroke) strokes.remove(last) else if (last is Memo) memos.remove(last)
        save()
        return true
    }

    fun clear() {
        strokes.clear(); memos.clear(); history.clear(); save()
    }

    fun save() {
        val o = JSONObject()
        val sa = JSONArray()
        for (s in strokes) {
            val j = JSONObject()
            j.put("p", s.page); j.put("h", s.highlight); j.put("c", s.color); j.put("w", s.width.toDouble())
            val pts = JSONArray()
            for (v in s.pts) pts.put(Math.round(v * 10) / 10.0)
            j.put("pts", pts)
            sa.put(j)
        }
        val ma = JSONArray()
        for (m in memos) {
            val j = JSONObject()
            j.put("p", m.page); j.put("x", m.x.toDouble()); j.put("y", m.y.toDouble()); j.put("t", m.text)
            ma.put(j)
        }
        o.put("strokes", sa); o.put("memos", ma)
        val text = o.toString()
        Thread {
            try {
                if (strokes.isEmpty() && memos.isEmpty()) file.delete() else {
                    val tmp = File(file.parentFile, file.name + ".tmp")
                    tmp.writeText(text, Charsets.UTF_8)
                    if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
                }
            } catch (e: Exception) {
            }
        }.start()
    }

    companion object {
        private fun dir(c: Context) = File(c.filesDir, "annot").also { it.mkdirs() }

        private fun hash(s: String): String =
            MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

        fun load(c: Context, key: String): AnnotStore {
            val st = AnnotStore(File(dir(c), hash(key) + ".json"))
            try {
                if (st.file.exists()) {
                    val o = JSONObject(st.file.readText(Charsets.UTF_8))
                    val sa = o.optJSONArray("strokes") ?: JSONArray()
                    for (i in 0 until sa.length()) {
                        val j = sa.getJSONObject(i)
                        val p = j.getJSONArray("pts")
                        st.strokes.add(
                            Stroke(j.getInt("p"), j.optBoolean("h"), j.getInt("c"), j.getDouble("w").toFloat(),
                                FloatArray(p.length()) { p.getDouble(it).toFloat() })
                        )
                    }
                    val ma = o.optJSONArray("memos") ?: JSONArray()
                    for (i in 0 until ma.length()) {
                        val j = ma.getJSONObject(i)
                        st.memos.add(Memo(j.getInt("p"), j.getDouble("x").toFloat(), j.getDouble("y").toFloat(), j.optString("t")))
                    }
                }
            } catch (e: Exception) {
            }
            return st
        }

        /** 모든 문서의 표시 지우기(설정) */
        fun clearAll(c: Context): Int {
            val fs = dir(c).listFiles() ?: return 0
            fs.forEach { it.delete() }
            return fs.size
        }
    }
}
