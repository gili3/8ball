package com.gili.billiards

// معايرة الطاولة (ببكسلات الشاشة): 6 جيوب (علوي أيسر/أوسط/أيمن ثم سفلي أيسر/أوسط/أيمن) + حدود القماش الداخلية
class Calib(val w: Int, val h: Int, val pk: FloatArray, val l: Float, val t: Float, val r: Float, val b: Float) {
  fun encode(): String = buildString {
    append(w).append(',').append(h)
    for (v in pk) append(',').append(v)
    append(',').append(l).append(',').append(t).append(',').append(r).append(',').append(b)
  }

  companion object {
    fun decode(s: String?): Calib? {
      if (s.isNullOrEmpty()) return null
      val p = s.split(',')
      if (p.size != 18) return null
      return try {
        Calib(p[0].toInt(), p[1].toInt(), FloatArray(12) { p[2 + it].toFloat() },
          p[14].toFloat(), p[15].toFloat(), p[16].toFloat(), p[17].toFloat())
      } catch (e: Exception) { null }
    }
  }
}
