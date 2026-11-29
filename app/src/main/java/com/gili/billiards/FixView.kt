package com.gili.billiards
import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

// شاشة تصحيح يدوي: اضغط كرة لتبديل نوعها (مصمتة ← مخططة ← سوداء ← بيضاء ← ليست كرة)، أو اضغط مكاناً فارغاً لإضافة كرة لم تُكتشف
class FixView(c: Context, balls: List<Ball>, private val r: Float,
              private val onDone: (List<Ov>) -> Unit, private val onCancel: () -> Unit) : View(c) {
  private class E(val x: Float, val y: Float, var type: Int, val orig: Int, val added: Boolean)
  private val es = ArrayList<E>()
  private val dn = c.resources.displayMetrics.density
  private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
  private val f = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD; color = Color.WHITE }

  init { for (b in balls) es.add(E(b.x, b.y, b.type, b.type, false)) }

  private fun pill(): RectF {
    val pw = min(width * 0.92f, 560 * dn); val ph = 52 * dn
    return RectF(width / 2f - pw / 2, 12 * dn, width / 2f + pw / 2, 12 * dn + ph)
  }

  private fun colorOf(t: Int): Int = when (t) {
    Analyzer.T_SOLID -> 0xFF42A5F5.toInt()
    Analyzer.T_STRIPE -> 0xFFFFA726.toInt()
    Analyzer.T_EIGHT -> 0xFFEEEEEE.toInt()
    Analyzer.T_CUE -> 0xFFFFFFFF.toInt()
    Analyzer.T_IGN -> 0xFFFF5252.toInt()
    else -> 0xFFFFEB3B.toInt()
  }

  private fun labelOf(t: Int): String = when (t) {
    Analyzer.T_SOLID -> "●"
    Analyzer.T_STRIPE -> "◐"
    Analyzer.T_EIGHT -> "8"
    Analyzer.T_CUE -> "○"
    Analyzer.T_IGN -> "✕"
    else -> "?"
  }

  private fun next(t: Int): Int = when (t) {
    Analyzer.T_SOLID -> Analyzer.T_STRIPE
    Analyzer.T_STRIPE -> Analyzer.T_EIGHT
    Analyzer.T_EIGHT -> Analyzer.T_CUE
    Analyzer.T_CUE -> Analyzer.T_IGN
    else -> Analyzer.T_SOLID
  }

  override fun onDraw(cv: Canvas) {
    cv.drawColor(Color.argb(70, 0, 0, 0))
    for (e in es) {
      val col = colorOf(e.type)
      f.color = Color.argb(70, Color.red(col), Color.green(col), Color.blue(col)); cv.drawCircle(e.x, e.y, r, f)
      p.color = col; p.strokeWidth = 3 * dn; cv.drawCircle(e.x, e.y, r, p)
      tp.color = col; tp.textSize = r * 1.15f
      cv.drawText(labelOf(e.type), e.x, e.y + tp.textSize * 0.35f, tp)
    }
    val pr = pill()
    f.color = Color.argb(225, 0, 0, 0); cv.drawRoundRect(pr, 18 * dn, 18 * dn, f)
    val msg = "اضغط الكرة لتغيير نوعها ● ◐ 8 ○ ✕ — مكان فارغ = إضافة كرة"
    tp.color = Color.WHITE; tp.textSize = 14 * dn
    val avail = pr.width() - 120 * dn
    while (tp.measureText(msg) > avail && tp.textSize > 9 * dn) tp.textSize -= dn
    cv.drawText(msg, pr.centerX(), pr.centerY() + tp.textSize * 0.35f, tp)
    tp.textSize = 22 * dn
    cv.drawText("✕", pr.left + 28 * dn, pr.centerY() + tp.textSize * 0.35f, tp)
    cv.drawText("✔", pr.right - 28 * dn, pr.centerY() + tp.textSize * 0.35f, tp)
  }

  override fun onTouchEvent(e: MotionEvent): Boolean {
    if (e.actionMasked != MotionEvent.ACTION_UP) return true
    val pr = pill()
    if (pr.contains(e.x, e.y)) {
      if (e.x < pr.left + 56 * dn) onCancel()
      else if (e.x > pr.right - 56 * dn) {
        onDone(es.filter { (it.added || it.type != it.orig) && !(it.added && it.type == Analyzer.T_IGN) }
          .map { Ov(it.x, it.y, it.type, it.added) })
      }
      return true
    }
    var best: E? = null; var bd = Float.MAX_VALUE
    for (q in es) { val dd = hypot(q.x - e.x, q.y - e.y); if (dd < bd) { bd = dd; best = q } }
    if (best != null && bd <= 1.4f * r) best.type = next(best.type)
    else es.add(E(e.x, e.y, Analyzer.T_SOLID, Analyzer.T_SOLID, true))
    invalidate()
    return true
  }
}
