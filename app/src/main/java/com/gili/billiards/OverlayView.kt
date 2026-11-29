package com.gili.billiards
import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.View
import kotlin.math.hypot
import kotlin.math.max

// طبقة الرسم فوق اللعبة — تقرأ من المشهد الدائم (Scene) مباشرة، فلا تُمسح عند تحريك الكرات.
// خطان فقط: (1) سماوي: اتجاه التصويب مع الارتدادات، دائماً ظاهر  (2) أخضر: الكرة الهدف ← الجيب (مباشر، أو بارتداد إن لم يوجد مباشر)
// + دائرة بيضاء للكرة الشبحية المثالية.
class OverlayView(c: Context) : View(c) {
  var scene: Scene? = null
  var aimText = ""
  var aimCol = Color.WHITE
  var table: Calib? = null
  var tableUntil = 0L
  private val dn = c.resources.displayMetrics.density
  private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
  private val f = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
  private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.argb(190, 0, 0, 0) }
  private val path = Path()
  private val magenta = 0xFFFF40FF.toInt()
  private val orange = 0xFFFFA726.toInt()

  private fun ln(cv: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, col: Int, w: Float) {
    p.color = col; p.strokeWidth = w; cv.drawLine(x1, y1, x2, y2, p)
  }
  private fun poly(cv: Canvas, a: FloatArray, col: Int, w: Float, dashed: Boolean, maxLen: Float = Float.MAX_VALUE) {
    if (a.size < 4) return
    path.reset(); path.moveTo(a[0], a[1])
    var i = 2; var used = 0f
    while (i + 1 < a.size) {
      val sx = a[i - 2]; val sy = a[i - 1]; val sl = hypot(a[i] - sx, a[i + 1] - sy)
      if (used + sl > maxLen) { val k = (maxLen - used) / max(sl, 1e-3f); path.lineTo(sx + (a[i] - sx) * k, sy + (a[i + 1] - sy) * k); break }
      path.lineTo(a[i], a[i + 1]); used += sl; i += 2
    }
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

  override fun onDraw(cv: Canvas) {
    val w = 2.8f * dn
    val tb = table
    if (tb != null && SystemClock.uptimeMillis() < tableUntil) {
      p.color = Color.argb(170, 64, 196, 255); p.strokeWidth = 1.5f * dn
      cv.drawRect(tb.l, tb.t, tb.r, tb.b, p)
      for (k in 0 until 6) cv.drawCircle(tb.pk[2 * k], tb.pk[2 * k + 1], 10 * dn, p)
    }
    val sc = scene ?: return
    val cue = sc.cue() ?: return
    val sel = sc.selShot()
    val ar = sc.aimRes
    val cyan = 0xFF40C4FF.toInt()

    // الخط 1: اتجاه التصويب — دائماً ظاهر مع الارتدادات (حيّ من اللعبة، وإلا متقطع = الاتجاه المقترح)
    if (ar != null) {
      poly(cv, ar.path, cyan, w, !sc.aimIsLive)
      var k = 0
      while (k + 2 < ar.bounces.size) { f.color = cyan; cv.drawCircle(ar.bounces[k], ar.bounces[k + 1], 3.2f * dn, f); k += 3 }
      if (!ar.gx.isNaN()) { p.color = cyan; p.strokeWidth = w * 0.8f; cv.drawCircle(ar.gx, ar.gy, ar.r, p) }
    }

    if (sel != null) {
      // موضع الكرة الشبحية المثالي: الدائرة البيضاء التي يجب أن يمرّ بها خطك
      p.color = Color.WHITE; p.strokeWidth = w * 0.9f; cv.drawCircle(sel.gx, sel.gy, sel.r, p)
      // الخط 2: إدخال الكرة — مباشر، أو بارتداد عن جدار إن لم توجد ضربة مباشرة
      if (sel.bx.isNaN()) ln(cv, sel.tx, sel.ty, sel.px, sel.py, Color.GREEN, w)
      else {
        ln(cv, sel.tx, sel.ty, sel.bx, sel.by, Color.GREEN, w); ln(cv, sel.bx, sel.by, sel.px, sel.py, Color.GREEN, w)
        f.color = Color.GREEN; cv.drawCircle(sel.bx, sel.by, 3.2f * dn, f)
      }
      p.color = Color.GREEN; p.strokeWidth = w; cv.drawCircle(sel.tx, sel.ty, sel.r * 1.15f, p)
      f.color = Color.argb(150, 0, 255, 0); cv.drawCircle(sel.px, sel.py, sel.r * 0.6f, f)
      // بقية الاقتراحات: رقم صغير فوق الكرة الهدف فقط (بلا خطوط)
      val si = sc.selIndex()
      for ((k, s) in sc.shots.withIndex()) if (k != si) tag(cv, "${k + 1}", s.tx, s.ty - s.r * 2.2f, Color.argb(200, 255, 255, 255), 12 * dn)
      // شارة واحدة بجانب البيضاء: القوة + تصحيح التصويب (+ تحذير إن كانت البيضاء ستدخل جيباً)
      val dx = sel.gx - sel.cx; val dy = sel.gy - sel.cy
      val l = max(1f, hypot(dx, dy)); val off = sel.r * 2.8f
      val txt = "${sel.power}%" + (if (sel.bx.isNaN()) "" else " ↩") + (if (aimText.isNotEmpty()) "  $aimText" else "") + (if (sel.scratch) "  ⚠" else "")
      tp.textSize = 15f * dn
      val hw = tp.measureText(txt) / 2 + 8 * dn; val hh = tp.textSize / 2 + 4 * dn
      val lx = (sel.cx - dy / l * off).coerceIn(hw, max(hw, width - hw))
      val ly = (sel.cy + dx / l * off).coerceIn(hh, max(hh, height - hh))
      cv.drawRoundRect(lx - hw, ly - hh, lx + hw, ly + hh, hh, hh, bg)
      tp.color = if (aimText.isNotEmpty()) aimCol else when { sel.power < 45 -> Bubble.GREEN; sel.power < 75 -> Bubble.AMBER; else -> 0xFFFF6B5B.toInt() }
      cv.drawText(txt, lx, ly + tp.textSize * 0.35f, tp)
    }
  }
}
