package com.gili.billiards
import android.content.Context
import android.graphics.*
import android.view.View

class OverlayView(c: Context) : View(c) {
  var shots: List<Shot> = emptyList()
  var idx = 0
  private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 7f; style = Paint.Style.STROKE }
  override fun onDraw(cv: Canvas) {
    if (shots.isEmpty()) return
    val s = shots[idx % shots.size]
    p.color = Color.YELLOW; cv.drawLine(s.cx, s.cy, s.gx, s.gy, p)
    p.color = Color.WHITE; cv.drawCircle(s.gx, s.gy, s.r, p)
    p.color = Color.GREEN
    if (s.bx.isNaN()) cv.drawLine(s.tx, s.ty, s.px, s.py, p)
    else { cv.drawLine(s.tx, s.ty, s.bx, s.by, p); cv.drawLine(s.bx, s.by, s.px, s.py, p) }
  }
}
