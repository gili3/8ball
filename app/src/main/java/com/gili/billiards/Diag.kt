package com.gili.billiards

import android.util.Log
import java.util.concurrent.ConcurrentHashMap

// تسجيل الأخطاء بدل ابتلاعها. التسجيل محدود المعدّل لكل موضع (مرة كل 5 ثوانٍ)
// حتى لا يُغرق Logcat حين يتكرر الخطأ نفسه في حلقة tick أو في المحاكاة.
object Diag {
  private const val TAG = "8BallAssist"
  private const val WINDOW_MS = 5000L
  private val last = ConcurrentHashMap<String, Long>()
  private val skipped = ConcurrentHashMap<String, Int>()
  @Volatile var lastError: String = ""
    private set

  fun e(where: String, t: Throwable) {
    lastError = "$where: ${t.javaClass.simpleName}: ${t.message}"
    val now = System.currentTimeMillis()
    val prev = last[where]
    if (prev != null && now - prev < WINDOW_MS) { skipped.merge(where, 1, Int::plus); return }
    last[where] = now
    val sk = skipped.remove(where) ?: 0
    val suffix = if (sk > 0) " (+$sk مكرر)" else ""
    try { Log.e(TAG, "[$where] ${t.message}$suffix", t) } catch (_: Throwable) { System.err.println("[$TAG][$where] $t") }
  }

  fun w(where: String, msg: String) {
    try { Log.w(TAG, "[$where] $msg") } catch (_: Throwable) { System.err.println("[$TAG][$where] $msg") }
  }
}
