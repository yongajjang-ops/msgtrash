package com.example.msgtrash

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    fun numbers(c: Context): MutableSet<String> =
        sp(c).getStringSet("numbers", emptySet())!!.toMutableSet()

    fun saveNumbers(c: Context, s: Set<String>) =
        sp(c).edit().putStringSet("numbers", s).apply()

    fun enabled(c: Context) = sp(c).getBoolean("enabled", false)
    fun setEnabled(c: Context, v: Boolean) = sp(c).edit().putBoolean("enabled", v).apply()

    fun hour(c: Context) = sp(c).getInt("hour", 3)
    fun minute(c: Context) = sp(c).getInt("minute", 0)
    fun setTime(c: Context, h: Int, m: Int) =
        sp(c).edit().putInt("hour", h).putInt("minute", m).apply()

    /** 예약 시각이 됐지만 아직 실행하지 못한 상태 (폰이 잠겨 있을 때) */
    fun pending(c: Context) = sp(c).getBoolean("pending", false)
    fun setPending(c: Context, v: Boolean) = sp(c).edit().putBoolean("pending", v).apply()

    fun askedContacts(c: Context) = sp(c).getBoolean("askedContacts", false)
    fun setAskedContacts(c: Context, v: Boolean) = sp(c).edit().putBoolean("askedContacts", v).apply()

    /** 수동 실행이 끝난 뒤 앱을 열면 실행 기록을 바로 보여주기 위한 표시 */
    fun showLogFlag(c: Context) = sp(c).getBoolean("showLog", false)
    fun setShowLogFlag(c: Context, v: Boolean) = sp(c).edit().putBoolean("showLog", v).apply()

    fun log(c: Context): String = sp(c).getString("log", "") ?: ""
    fun clearLog(c: Context) = sp(c).edit().remove("log").apply()

    @Synchronized
    fun appendLog(c: Context, line: String) {
        val t = SimpleDateFormat("MM-dd HH:mm:ss", Locale.KOREA).format(Date())
        var s = log(c) + "[$t] $line\n"
        if (s.length > 12000) {
            val cut = s.length - 9000
            val nl = s.indexOf('\n', cut)
            s = if (nl >= 0) s.substring(nl + 1) else s.takeLast(9000)
        }
        sp(c).edit().putString("log", s).apply()
    }

    /** 글자(한글/영문)가 들어 있으면 번호가 아니라 '대화 이름'으로 취급 */
    fun isName(raw: String) = raw.any { it.isLetter() }

    /** 010-1234-5678, +82 10-1234-5678, 821012345678 -> 01012345678 */
    fun normalize(raw: String): String {
        var d = raw.filter { it.isDigit() }
        if (d.startsWith("82") && d.length >= 10) d = "0" + d.substring(2)
        return d
    }
}
