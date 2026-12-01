package com.gili.billiards
import org.json.JSONObject
import java.io.File
import kotlin.math.*

// نموذج احتمال نجاح الضربة (انحدار لوجستي) يُدرَّب خارج الجهاز على بيانات ShotLog (tools/train_shots.py)
// ويُستورد كملف shotmodel.json. الميزات تُحسب هنا فقط وتُسجَّل في البيانات كما هي، فلا يوجد تعريفان مختلفان.
object ShotModel {
  const val N = 6
  private class Params(val mean: DoubleArray, val sd: DoubleArray, val w: DoubleArray, val b: Double, val n: Int)
  @Volatile private var p: Params? = null
  val loaded: Boolean get() = p != null
  val samples: Int get() = p?.n ?: 0

  fun set(mean: DoubleArray, sd: DoubleArray, w: DoubleArray, b: Double, n: Int) {
    if (mean.size != N || sd.size != N || w.size != N) return
    p = Params(mean.copyOf(), DoubleArray(N) { if (sd[it] > 1e-9) sd[it] else 1.0 }, w.copyOf(), b, n)
  }
  fun clear() { p = null }

  fun load(f: File): Boolean {
    try {
      if (!f.exists()) return false
      val o = JSONObject(f.readText())
      if (o.getInt("v") != 1) return false
      fun arr(k: String): DoubleArray {
        val a = o.getJSONArray(k)
        if (a.length() != N) throw IllegalArgumentException(k)
        return DoubleArray(N) { a.getDouble(it) }
      }
      set(arr("mean"), arr("std"), arr("w"), o.getDouble("b"), o.optInt("n", 0))
      return loaded
    } catch (e: Exception) { Diag.e("ShotModel.load", e); return false }
  }

  // الميزات: زاوية القطع (راديان)، مسافة البيضاء←الشبحية، مسافة الهدف←الجيب (÷100 بوصة)، ضربة جدار، جيب جانبي، قطع×مسافة الجيب
  fun features(tm: TableMap, s: Shot): DoubleArray {
    val d1 = hypot((tm.u(s.gx) - tm.u(s.cx)).toDouble(), (tm.v(s.gy) - tm.v(s.cy)).toDouble()) / 100.0
    val d2 = hypot((tm.u(s.px) - tm.u(s.tx)).toDouble(), (tm.v(s.py) - tm.v(s.ty)).toDouble()) / 100.0
    val cut = Math.toRadians(s.cut.toDouble())
    val side = if (s.pocketIdx == 1 || s.pocketIdx == 4) 1.0 else 0.0
    return doubleArrayOf(cut, d1, d2, if (s.bx.isNaN()) 0.0 else 1.0, side, cut * d2)
  }

  // احتمال دخول الهدف (0..1) لضربة بهذه الميزات؛ 0.5 إن لم يُحمَّل نموذج
  fun prob(f: DoubleArray): Double {
    val q = p ?: return 0.5
    if (f.size != N) return 0.5
    var z = q.b
    for (i in 0 until N) z += q.w[i] * (f[i] - q.mean[i]) / q.sd[i]
    return 1.0 / (1.0 + exp(-z))
  }
}
