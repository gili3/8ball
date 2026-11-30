package com.gili.billiards
import kotlin.math.abs

// معاملات الفيزياء — تُقاس من تجارب فعلية على خط اللعبة نفسه (الساق المنعكسة عن الجدار) وتُحفظ بين التشغيلات
object Physics {
  const val E_MIN = 0.6f; const val E_MAX = 1.1f
  @Volatile var eN = 1f                 // معامل ارتداد الجدار على المحور العمودي (1 = انعكاس مثالي)
  private val samples = ArrayList<Float>()

  // يضيف عيّنة قياس؛ يرجع true إذا تغيّر المعامل فعلاً (وسيط آخر 40 عيّنة، بعد 8 على الأقل)
  fun addEsample(e: Float): Boolean {
    if (e.isNaN() || e < E_MIN || e > E_MAX) return false
    samples.add(e); if (samples.size > 40) samples.removeAt(0)
    if (samples.size < 8) return false
    val s = samples.sorted(); val m = s[s.size / 2]
    if (abs(m - eN) < 0.005f) return false
    eN = m; return true
  }
  fun clearSamples() { samples.clear() }
  val sampleCount: Int get() = samples.size

  // نقطة «الفرد» للجدار: الهدف المنعكس الذي يجعل الخط المستقيم نحوه هو المسار الحقيقي بعد الارتداد
  fun unfold(coord: Float, wall: Float, e: Float): Float = wall + (wall - coord) / e
}
