package com.gili.billiards
import android.content.Context
import android.graphics.*
import android.view.View

class OverlayView(c: Context) : View(c) {
  var shots: List<Shot> = emptyList()
  var idx = 0
  private val dn = c.resources.displayMetrics.density
  private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
  private val f = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  override fun onDraw(cv: Canvas) {
    if (shots.isEmpty()) return
    val s = shots[idx % shots.size]
    p.strokeWidth = 2.5f * dn
    // خط الكرة البيضاء → موضع التماس
    p.color = Color.YELLOW; cv.drawLine(s.cx, s.cy, s.gx, s.gy, p)
    // الكرة الشبحية
    p.color = Color.WHITE; cv.drawCircle(s.gx, s.gy, s.r, p)
    // مسار الكرة الهدف نحو الجيب
    p.color = Color.GREEN
    if (s.bx.isNaN()) cv.drawLine(s.tx, s.ty, s.px, s.py, p)
    else { cv.drawLine(s.tx, s.ty, s.bx, s.by, p); cv.drawLine(s.bx, s.by, s.px, s.py, p) }
    // علامة الجيب والكرة الهدف
    cv.drawCircle(s.tx, s.ty, s.r * 1.15f, p)
    f.color = Color.argb(150, 0, 255, 0); cv.drawCircle(s.px, s.py, s.r * 0.6f, f)
  }
}
