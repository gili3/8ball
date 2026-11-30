package com.gili.billiards

// إحداثيات طاولة موحّدة بالبوصة (طاولة 100×50) مستقلة عن دقة الشاشة وعن طراز الطاولة:
// u = (x - يسار القماش) / وحدة، v = (y - أعلى القماش) / وحدة، وحدة = عرض القماش / 100
class TableMap(val cal: Calib, val rPx: Float) {
  val unit: Float = (cal.r - cal.l) / 100f
  fun u(x: Float) = (x - cal.l) / unit
  fun v(y: Float) = (y - cal.t) / unit
  fun x(u: Float) = cal.l + u * unit
  fun y(v: Float) = cal.t + v * unit
  val widthIn: Float get() = 100f
  val heightIn: Float get() = (cal.b - cal.t) / unit
  val aspect: Float get() = (cal.r - cal.l) / (cal.b - cal.t)
  val ballRadiusIn: Float get() = rPx / unit
  // نصف قطر الكرة المتوقع بالبكسل لهذه الطاولة (نسبة ثابتة في اللعبة)
  val expectedRadiusPx: Float get() = (cal.r - cal.l) * TableCalibrator.BALL_R_RATIO
}
