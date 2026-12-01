package com.gili.billiards

// معايرة الطاولة (ببكسلات الشاشة): 6 جيوب (علوي أيسر/أوسط/أيمن ثم سفلي أيسر/أوسط/أيمن) + حدود القماش الداخلية
class Calib(val w: Int, val h: Int, val pk: FloatArray, val l: Float, val t: Float, val r: Float, val b: Float) {
  fun encode(): String = buildString {
    append(w).append(',').append(h)
    for (v in pk) append(',').append(v)
    append(',').append(l).append(',').append(t).append(',').append(r).append(',').append(b)
  }

  companion object {
    // معايرة ثابتة لتخطيط الطاولة في اللعبة (قيست من لقطات 2400×1080؛ كل الطاولات المصوّرة بنفس الموضع).
    // تُستخدم ما لم توجد معايرة يدوية، وتُحجَّم لأي شاشة أفقية بنفس النسبة تقريباً.
    fun preset(w: Int, h: Int): Calib? {
      if (w <= 0 || h <= 0) return null
      val asp = w.toFloat() / h
      if (asp < 2.15f || asp > 2.3f) return null   // 2400/1080 = 2.222
      val sx = w / 2400f; val sy = h / 1080f
      val px = floatArrayOf(448f, 1200f, 1952f, 448f, 1200f, 1952f)
      val py = floatArrayOf(233f, 214f, 233f, 1008f, 1022f, 1008f)
      val pk = FloatArray(12)
      for (k in 0 until 6) { pk[2 * k] = px[k] * sx; pk[2 * k + 1] = py[k] * sy }
      return Calib(w, h, pk, 470f * sx, 253f * sy, 1928f * sx, 985f * sy)
    }

    fun decode(s: String?): Calib? {
      if (s.isNullOrEmpty()) return null
      val p = s.split(',')
      if (p.size != 18) return null
      return try {
        Calib(p[0].toInt(), p[1].toInt(), FloatArray(12) { p[2 + it].toFloat() },
          p[14].toFloat(), p[15].toFloat(), p[16].toFloat(), p[17].toFloat())
      } catch (e: Exception) { Diag.e("Calib.decode", e); null }
    }
  }
}
