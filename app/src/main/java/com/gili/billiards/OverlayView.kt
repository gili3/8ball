package com.gili.billiards
import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.View
import kotlin.math.hypot
import kotlin.math.max

class OverlayView(c: Context) : View(c) {
  var shots: List<Shot> = emptyList()
  var idx = 0
  var aimText = ""     // تصحيح التصويب الحالي مقارنة بالضربة المقترحة
  var aimCol = Color.WHITE
  var aimRes: AimRes? = null   // خط التصويب الحالي ممتداً مع الارتدادات
  var table: Calib? = null     // الطاولة المكتشفة تُرسم ثوانيَ قليلة للتحقق
  var tableUntil = 0L
  private val dn = c.resources.displayMetrics.density
  private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
  private val f = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
  private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.argb(190, 0, 0, 0) }
  private val path = Path()
  private val magenta = 0xFFFF40FF.toInt()
  private val blue = 0xFF40C4FF.toInt()
  private val orange = 0xFFFFA726.toInt()

  private fun ln(cv: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, col: Int, w: Float) {
    p.color = col; p.strokeWidth = w; cv.drawLine(x1, y1, x2, y2, p)
  }
  private fun ring(cv: Canvas, x: Float, y: Float, r: Float, col: Int, w: Float) {
    p.color = col; p.strokeWidth = w; cv.drawCircle(x, y, r, p)
  }
  private fun poly(cv: Canvas, a: FloatArray, col: Int, w: Float, dashed: Boolean) {
    if (a.size < 4) return
    path.reset(); path.moveTo(a[0], a[1])
    var i = 2
    while (i + 1 < a.size) { path.lineTo(a[i], a[i + 1]); i += 2 }
    p.color = col; p.strokeWidth = w
    if (dashed) p.pathEffect = DashPathEffect(floatArrayOf(12 * dn, 7 * dn), 0f)
    cv.drawPath(path, p)
    p.pathEffect = null
  }
  private fun tag(cv: Canvas, txt: String, x: Float, y: Float, col: Int, size: Float) {
    tp.textSize = size
    val hw = tp.measureText(txt) / 2 + 6 * dn; val hh = size / 2 + 3 * dn
    val cx = x.coerceIn(hw, max(hw, width - hw)); val cy = y.coerceIn(hh, max(hh, height - hh))
    cv.drawRoundRect(cx - hw, cy - hh, cx + hw, cy + hh, hh, hh, bg)
    tp.color = col
    cv.drawText(txt, cx, cy + size * 0.35f, tp)
  }

  // خط التصويب الحالي (مقروء من اللعبة) ممتداً: الارتدادات + أين تصطدم + أين تذهب الكرتان بعد ذلك
  private fun drawAim(cv: Canvas, a: AimRes, w: Float) {
    val t = w * 0.85f
    poly(cv, a.path, magenta, t, true)
    if (!a.gx.isNaN()) {
      p.color = magenta; p.strokeWidth = t; cv.drawCircle(a.gx, a.gy, a.r, p)
      poly(cv, a.obj, blue, t, true)
      poly(cv, a.cue, orange, t, true)
      if (a.objPocket && a.obj.size >= 2) tag(cv, "✔", a.obj[a.obj.size - 2], a.obj[a.obj.size - 1], Bubble.GREEN, 15 * dn)
    }
    if (a.scratch) {
      val e = if (a.cue.size >= 2) a.cue else a.path
      if (e.size >= 2) tag(cv, "⚠ البيضاء تدخل الجيب", e[e.size - 2], e[e.size - 1], 0xFFFF6B5B.toInt(), 13 * dn)
    }
    var i = 0
    while (i + 2 < a.bounces.size) {
      tag(cv, "${a.bounces[i + 2].toInt()}°", a.bounces[i], a.bounces[i + 1], magenta, 12 * dn)
      i += 3
    }
  }

  // اقتراح غير محدد: خط رفيع شفاف مع رقمه
  private fun drawOther(cv: Canvas, s: Shot, k: Int, w: Float) {
    val t = w * 0.6f
    p.color = Color.argb(125, 255, 255, 255); p.strokeWidth = t
    cv.drawLine(s.cx, s.cy, s.gx, s.gy, p)
    cv.drawCircle(s.gx, s.gy, s.r, p)
    if (s.bx.isNaN()) cv.drawLine(s.tx, s.ty, s.px, s.py, p)
    else { cv.drawLine(s.tx, s.ty, s.bx, s.by, p); cv.drawLine(s.bx, s.by, s.px, s.py, p) }
    tag(cv, "${k + 1}", s.gx, s.gy - s.r * 2.3f, Color.WHITE, 14 * dn)
  }

  private fun drawSel(cv: Canvas, s: Shot, k: Int, w: Float) {
    // خط الكرة البيضاء → موضع التماس
    ln(cv, s.cx, s.cy, s.gx, s.gy, Color.YELLOW, w)
    // الكرة الشبحية
    ring(cv, s.gx, s.gy, s.r, Color.WHITE, w)
    // مسار الكرة الهدف نحو الجيب
    if (s.bx.isNaN()) ln(cv, s.tx, s.ty, s.px, s.py, Color.GREEN, w)
    else { ln(cv, s.tx, s.ty, s.bx, s.by, Color.GREEN, w); ln(cv, s.bx, s.by, s.px, s.py, Color.GREEN, w) }
    // علامة الكرة الهدف والجيب
    ring(cv, s.tx, s.ty, s.r * 1.15f, Color.GREEN, w)
    f.color = Color.argb(150, 0, 255, 0); cv.drawCircle(s.px, s.py, s.r * 0.6f, f)
    // اتجاه البيضاء بعد الاصطدام
    poly(cv, s.after, orange, w * 0.85f, true)
    if (s.scratch && s.after.size >= 2) tag(cv, "⚠ سكراتش", s.after[s.after.size - 2], s.after[s.after.size - 1], 0xFFFF6B5B.toInt(), 13 * dn)
    tag(cv, "${k + 1}", s.gx, s.gy - s.r * 2.3f, Color.YELLOW, 15 * dn)

    // تلميح القوة بجانب الكرة البيضاء (على الجانب، بعيداً عن عصا اللعبة التي تكون خلف الكرة)
    val dx = s.gx - s.cx; val dy = s.gy - s.cy
    val l = max(1f, hypot(dx, dy))
    val off = s.r * 2.8f
    val txt = "${s.power}%"
    tp.textSize = 16f * dn
    val hw = tp.measureText(txt) / 2 + 8 * dn; val hh = tp.textSize / 2 + 4 * dn
    val lx = (s.cx - dy / l * off).coerceIn(hw, max(hw, width - hw))
    val ly = (s.cy + dx / l * off).coerceIn(hh, max(hh, height - hh))
    cv.drawRoundRect(lx - hw, ly - hh, lx + hw, ly + hh, hh, hh, bg)
    tp.color = when { s.power < 45 -> Bubble.GREEN; s.power < 75 -> Bubble.AMBER; else -> 0xFFFF6B5B.toInt() }
    cv.drawText(txt, lx, ly + tp.textSize * 0.35f, tp)
    if (aimText.isNotEmpty()) {
      tp.textSize = 15f * dn
      val aw = tp.measureText(aimText) / 2 + 8 * dn; val ah = tp.textSize / 2 + 4 * dn
      val ay = (ly + hh + ah + 4 * dn).coerceAtMost(height - ah)
      cv.drawRoundRect(lx - aw, ay - ah, lx + aw, ay + ah, ah, ah, bg)
      tp.color = aimCol; cv.drawText(aimText, lx, ay + tp.textSize * 0.35f, tp)
    }
  }

  override fun onDraw(cv: Canvas) {
    val w = 2.8f * dn
    val tb = table
    if (tb != null && SystemClock.uptimeMillis() < tableUntil) {
      p.color = Color.argb(170, 64, 196, 255); p.strokeWidth = 1.5f * dn
      cv.drawRect(tb.l, tb.t, tb.r, tb.b, p)
      for (k in 0 until 6) cv.drawCircle(tb.pk[2 * k], tb.pk[2 * k + 1], 10 * dn, p)
    }
    aimRes?.let { drawAim(cv, it, w) }
    if (shots.isEmpty()) return
    val sel = idx % shots.size
    for (k in shots.indices) if (k != sel) drawOther(cv, shots[k], k, w)
    drawSel(cv, shots[sel], sel, w)
  }
}
