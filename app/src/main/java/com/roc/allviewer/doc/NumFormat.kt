package com.roc.allviewer.doc

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * 엑셀 숫자 서식(0, #,##0.00, 0%, yyyy-mm-dd, h:mm 등)을 글자로 바꾼다.
 * 자주 쓰는 서식만 다루고, 모르는 서식은 일반 숫자로 보여 준다.
 */
object NumFormat {

    fun format(raw: String, code0: String, date1904: Boolean): String {
        val d = raw.toDoubleOrNull() ?: return raw
        if (code0.isBlank() || code0.equals("General", true) || code0 == "@") return general(d)
        return try {
            val sections = split(code0)
            var code = sections[0]
            var v = d
            if (d < 0 && sections.size > 1) { code = sections[1]; v = -d }
            else if (d == 0.0 && sections.size > 2) code = sections[2]
            val currency = Regex("""\[\$([^\-\]]*)[^\]]*]""").find(code)?.groupValues?.get(1) ?: ""
            code = code.replace(Regex("""\[\$[^\]]*]"""), currency)
                .replace(Regex("""\[(Red|Black|Blue|Green|Cyan|Magenta|White|Yellow|Color\s*\d+|[<>=][^\]]*)]""", RegexOption.IGNORE_CASE), "")
            if (isDate(code)) date(v, code, date1904) else number(v, code)
        } catch (e: Exception) {
            general(d)
        }
    }

    fun general(d: Double): String {
        if (d == Math.rint(d) && abs(d) < 1e15) return d.toLong().toString()
        if (abs(d) >= 1e11 || (abs(d) < 1e-9 && d != 0.0)) return String.format(Locale.US, "%.5E", d)
        var s = String.format(Locale.US, "%.10f", d).trimEnd('0')
        if (s.endsWith(".")) s = s.dropLast(1)
        // 엑셀 일반 서식처럼 유효 숫자 약 11자리
        if (s.replace("-", "").replace(".", "").length > 11) {
            val intLen = s.substringBefore('.').replace("-", "").length
            s = String.format(Locale.US, "%.${(11 - intLen).coerceAtLeast(0)}f", d).trimEnd('0').trimEnd('.')
        }
        return s
    }

    /** ; 로 나누기(따옴표 안 제외) */
    private fun split(code: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var q = false
        var i = 0
        while (i < code.length) {
            val ch = code[i]
            when {
                ch == '"' -> { q = !q; sb.append(ch) }
                ch == '\\' && i + 1 < code.length -> { sb.append(ch).append(code[i + 1]); i++ }
                ch == ';' && !q -> { out.add(sb.toString()); sb.setLength(0) }
                else -> sb.append(ch)
            }
            i++
        }
        out.add(sb.toString())
        return out
    }

    /** 따옴표 글·\글자를 뺀 서식 */
    private fun bare(code: String): String =
        code.replace(Regex("\"[^\"]*\""), "").replace(Regex("\\\\."), "").replace(Regex("_."), "")

    private fun isDate(code: String): Boolean {
        val b = bare(code).lowercase(Locale.ROOT).replace(Regex("\\[(h+|m+|s+)]"), "h")
        return b.any { it == 'y' || it == 'd' || it == 'h' || it == 's' } ||
            (b.contains('m') && !b.contains('0') && !b.contains('#'))
    }

    private val DOW = arrayOf("일", "월", "화", "수", "목", "금", "토")
    private val MON = arrayOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    private fun date(v: Double, code: String, date1904: Boolean): String {
        var days = floor(v).toLong()
        var secs = ((v - floor(v)) * 86400.0).roundToLong()
        if (secs >= 86400) { days++; secs -= 86400 }
        val cal = GregorianCalendar(if (date1904) 1904 else 1899, if (date1904) 0 else 11, if (date1904) 1 else 30)
        if (!date1904 && days < 61) cal.add(Calendar.DAY_OF_MONTH, 1)   // 1900-02-29 버그 보정
        cal.add(Calendar.DAY_OF_MONTH, days.toInt())
        val y = cal.get(Calendar.YEAR); val mo = cal.get(Calendar.MONTH) + 1; val dd = cal.get(Calendar.DAY_OF_MONTH)
        val dow = cal.get(Calendar.DAY_OF_WEEK) - 1
        var hh = (secs / 3600).toInt(); val mi = ((secs / 60) % 60).toInt(); val ss = (secs % 60).toInt()
        val ampm = Regex("AM/PM|A/P|오전/오후", RegexOption.IGNORE_CASE).containsMatchIn(code)
        val pm = hh >= 12
        if (ampm) { hh %= 12; if (hh == 0) hh = 12 }
        val out = StringBuilder()
        var i = 0
        var lastWasHour = false
        val lc = code.lowercase(Locale.ROOT)
        fun run(ch: Char): Int { var n = 0; while (i + n < lc.length && lc[i + n] == ch) n++; return n }
        while (i < code.length) {
            val ch = lc[i]
            when {
                code[i] == '"' -> {
                    val e = code.indexOf('"', i + 1).let { if (it < 0) code.length else it }
                    out.append(code, i + 1, e); i = e + 1; continue
                }
                code[i] == '\\' && i + 1 < code.length -> { out.append(code[i + 1]); i += 2; continue }
                code[i] == '_' && i + 1 < code.length -> { out.append(' '); i += 2; continue }
                code[i] == '*' && i + 1 < code.length -> { i += 2; continue }
                code[i] == '[' -> {
                    val e = code.indexOf(']', i).let { if (it < 0) code.length - 1 else it }
                    val inner = lc.substring(i + 1, e)
                    when {
                        inner.startsWith("h") -> { out.append((floor(v) * 24 + secs / 3600).toLong()); lastWasHour = true }
                        inner.startsWith("m") -> out.append((v * 1440).toLong())
                        inner.startsWith("s") -> out.append((v * 86400).toLong())
                    }
                    i = e + 1; continue
                }
                lc.startsWith("am/pm", i) -> { out.append(if (pm) "PM" else "AM"); i += 5; continue }
                lc.startsWith("a/p", i) -> { out.append(if (pm) "P" else "A"); i += 3; continue }
                code.startsWith("오전/오후", i) -> { out.append(if (pm) "오후" else "오전"); i += 5; continue }
                ch == 'y' -> { val n = run('y'); out.append(if (n <= 2) "%02d".format(y % 100) else y.toString()); i += n; lastWasHour = false; continue }
                ch == 'd' -> {
                    val n = run('d')
                    out.append(when (n) { 1 -> dd.toString(); 2 -> "%02d".format(dd); 3 -> DOW[dow]; else -> DOW[dow] + "요일" })
                    i += n; lastWasHour = false; continue
                }
                ch == 'h' -> { val n = run('h'); out.append(if (n >= 2) "%02d".format(hh) else hh.toString()); i += n; lastWasHour = true; continue }
                ch == 's' -> {
                    val n = run('s'); out.append(if (n >= 2) "%02d".format(ss) else ss.toString()); i += n
                    if (i < code.length && code[i] == '.') { var k = 0; i++; while (i < lc.length && lc[i] == '0') { k++; i++ }
                        if (k > 0) out.append('.').append("%0${k}d".format(0)) }
                    continue
                }
                ch == 'm' -> {
                    val n = run('m')
                    // h 뒤나 s 앞의 m 은 분
                    var j = i + n; while (j < lc.length && !lc[j].isLetter()) j++
                    val minute = n <= 2 && (lastWasHour || (j < lc.length && lc[j] == 's'))
                    out.append(
                        if (minute) (if (n == 2) "%02d".format(mi) else mi.toString())
                        else when (n) { 1 -> mo.toString(); 2 -> "%02d".format(mo); 3 -> MON[mo - 1]; 5 -> MON[mo - 1].take(1); else -> "${mo}월" }
                    )
                    i += n; lastWasHour = false; continue
                }
                ch == 'e' -> { out.append(y); i++; continue }
                ch == 'g' -> { i++; continue }
                else -> out.append(code[i])
            }
            i++
        }
        return out.toString()
    }

    private fun number(v0: Double, code: String): String {
        var v = v0
        val b = bare(code)
        if (b.contains('%')) v *= 100.0
        // 숫자 자리 부분 찾기
        val start = code.indexOfFirst { it == '0' || it == '#' || it == '?' }
        if (start < 0) {
            // 숫자 자리가 없는 서식(글만): 글만 보여 준다
            return literal(code)
        }
        var end = start
        while (end < code.length && (code[end] in "0#?,." || (code[end] == 'E' || code[end] == 'e') || ((code[end] == '+' || code[end] == '-') && end > 0 && code[end - 1] in "Ee"))) end++
        val body = code.substring(start, end)
        val prefix = literal(code.substring(0, start))
        val suffix = literal(code.substring(end))
        val sci = body.contains('E', true)
        val intPart = body.substringBefore('.').substringBefore('E').substringBefore('e')
        val decPart = if (body.contains('.')) body.substringAfter('.').substringBefore('E').substringBefore('e') else ""
        val minDec = decPart.count { it == '0' }
        val maxDec = decPart.count { it == '0' || it == '#' || it == '?' }
        val group = intPart.contains(',') && intPart.trimEnd(',').contains(',')
        // 끝의 , 는 천 단위 나누기
        var trail = 0
        var t = intPart
        while (t.endsWith(",")) { trail++; t = t.dropLast(1) }
        repeat(trail) { v /= 1000.0 }
        val minInt = t.count { it == '0' }
        var s = if (sci) String.format(Locale.US, "%.${maxDec}E", v) else {
            var x = String.format(Locale.US, if (group) "%,.${maxDec}f" else "%.${maxDec}f", v)
            if (maxDec > minDec && x.contains('.')) {
                var cut = 0
                while (cut < maxDec - minDec && x.endsWith("0")) { x = x.dropLast(1); cut++ }
                if (x.endsWith(".")) x = x.dropLast(1)
            }
            if (minInt == 0 && x.startsWith("0.")) x = x.substring(1)
            if (minInt == 0 && x == "0") x = ""
            x
        }
        if (v0 < 0 && code.indexOf('-') < 0 && !s.startsWith("-") && v < 0) s = "-" + s.trimStart('-')
        return prefix + s + suffix
    }

    private fun literal(part: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < part.length) {
            val ch = part[i]
            when {
                ch == '"' -> { val e = part.indexOf('"', i + 1).let { if (it < 0) part.length else it }; sb.append(part, i + 1, e); i = e }
                ch == '\\' && i + 1 < part.length -> { sb.append(part[i + 1]); i++ }
                ch == '_' && i + 1 < part.length -> { sb.append(' '); i++ }
                ch == '*' && i + 1 < part.length -> { i++ }
                ch == '@' -> {}
                else -> sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }
}
