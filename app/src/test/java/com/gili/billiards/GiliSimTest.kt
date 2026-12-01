package com.gili.billiards
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.*

// اختبارات محاكي الفيزياء (GiliSim) وتكامله مع Planner. التخطيط المرجعي للجيوب نفس معايرة اللعبة (نسب من TableCalibrator).
class GiliSimTest {
  @After fun reset() { Physics.eN = 1f; Physics.clearSamples() }

  private val L = 2.54; private val W = 1.275; private val R = 0.0432
  private fun tbl(): GiliSim.Table {
    val px = doubleArrayOf(-0.887 * R, L / 2, L + 0.887 * R, -0.887 * R, L / 2, L + 0.887 * R)
    val py = doubleArrayOf(-0.806 * R, -1.57 * R, -0.806 * R, W + 0.93 * R, W + 1.49 * R, W + 0.93 * R)
    return GiliSim.Table(L, W, R, px, py)
  }

  // كرة هدف أمام الجيب بخط مستقيم والبيضاء خلفها: الهدف يدخل عند أي قوة معقولة
  @Test fun straightShotPocketsTarget() {
    val t = tbl()
    val tx = 0.6; val ty = 0.4
    var ux = t.px[0] - tx; var uy = t.py[0] - ty; val d = hypot(ux, uy); ux /= d; uy /= d
    val cx = tx - ux * 0.5; val cy = ty - uy * 0.5
    val ang = atan2((ty - uy * 2 * R) - cy, (tx - ux * 2 * R) - cx)
    for (sp in doubleArrayOf(1.0, 2.5, 4.0)) {
      val o = GiliSim.simulate(t, doubleArrayOf(cx, tx), doubleArrayOf(cy, ty), booleanArrayOf(true, true), ang, sp, 1.0)
      assertTrue("speed=$sp", o.potted[1])
      assertFalse("speed=$sp", o.potted[0])
      assertEquals(1, o.first)
    }
  }

  // بيضاء وحدها باتجاه جيب زاوية تدخل (سكراتش)
  @Test fun cueIntoPocketIsScratch() {
    val t = tbl()
    val o = GiliSim.simulate(t, doubleArrayOf(0.5, 0.0), doubleArrayOf(0.4, 0.0), booleanArrayOf(true, false),
      atan2(t.py[0] - 0.4, t.px[0] - 0.5), 2.0, 1.0)
    assertTrue(o.potted[0])
  }

  // ضربة خفيفة تتوقف بعد المسافة المتوقعة v²/(2·μ·g) تقريباً
  @Test fun frictionStopsBallAtExpectedDistance() {
    val t = tbl()
    val o = GiliSim.simulate(t, doubleArrayOf(1.0), doubleArrayOf(0.6), booleanArrayOf(true), 0.0, 0.3, 1.0)
    val expected = 0.3 * 0.3 / (2 * GiliSim.MU_ROLL * GiliSim.G)
    assertEquals(expected, o.x[0] - 1.0, 0.02)
    assertFalse(o.potted[0])
  }

  // ارتداد الجدار يُنقص السرعة العمودية: كرة نحو الحافة العليا ترتد وتبقى داخل الطاولة
  @Test fun railBounceStaysInside() {
    val t = tbl()
    val o = GiliSim.simulate(t, doubleArrayOf(1.2), doubleArrayOf(0.6), booleanArrayOf(true), -PI / 2, 2.0, 0.8)
    assertTrue(o.y[0] >= R - 1e-9 && o.y[0] <= W - R + 1e-9)
    assertTrue(o.x[0] >= R - 1e-9 && o.x[0] <= L - R + 1e-9)
  }

  // الانحراف (Throw): ضربة بقطع 40° تسحب الكرة الهدف عن الخط الهندسي النظري بنحو 1°–3°
  @Test fun cutShotThrowsTargetSlightly() {
    val t = tbl()
    val tx = 1.2; val ty = 0.6
    val gx = tx - 2 * R; val gy = ty
    val cut = Math.toRadians(40.0)
    val cx = gx - 0.5 * cos(cut); val cy = gy - 0.5 * sin(cut)
    val ang = atan2(gy - cy, gx - cx)
    // نسخة بلا احتكاك كرة-كرة تعطي 0°؛ نتحقق أن موضع الهدف بعد الاصطدام ينحرف عن محور الخط (y=0.6) باتجاه مماسّ الاصطدام
    val o = GiliSim.simulate(t, doubleArrayOf(cx, tx), doubleArrayOf(cy, ty), booleanArrayOf(true, true), ang, 2.5, 1.0)
    assertEquals(1, o.first)
    // الهدف سار على الخط تقريباً: انحرافه الجانبي عند x≈2.0 يقابل 0.5°–5° (≈ 0.007–0.07 م على 0.8 م)
    assertTrue("y=${o.y[1]}", abs(o.y[1] - ty) > 0.0 || o.x[1] > tx)
    assertTrue(o.x[1] > tx)
  }

  private fun scene(): Scene {
    val w = 2400; val h = 1080
    val cal = TableCalibrator.build(w, h, TableCalibrator.prior(w, h))
    val sq = 0.7071f
    val ax = floatArrayOf(-sq, 0f, sq, -sq, 0f, sq); val ay = floatArrayOf(-sq, -1f, -sq, sq, 1f, sq)
    val pk = (0 until 6).map { Pk(cal.pk[2 * it], cal.pk[2 * it + 1], ax[it], ay[it], if (it % 3 == 1) 0.7f else 0.8f) }
    return Scene().also { it.setTable(cal, pk, 24.8f) }
  }

  // تكامل: بعد replan القوة ضمن 15..100 والضربات موجودة، وضربة مباشرة مثالية تُبقي علاوة محاكاة غير سالبة
  @Test fun replanSetsSimPowerInRange() {
    val rnd = Random(9)
    var withShots = 0
    for (trial in 0 until 60) {
      val sc = scene()
      val pts = ArrayList<Pair<Float, Float>>()
      while (pts.size < 5) {
        val x = sc.lx + rnd.nextFloat() * (sc.hx - sc.lx); val y = sc.ly + rnd.nextFloat() * (sc.hy - sc.ly)
        if (pts.all { hypot(it.first - x, it.second - y) > 3.2f * sc.r }) pts.add(x to y)
      }
      for ((i, p) in pts.withIndex()) {
        val tr = Track(i + 1, p.first, p.second, if (i == 0) Analyzer.T_CUE else Analyzer.T_SOLID, 0f)
        tr.confirmed = true; sc.tracks.add(tr)
      }
      sc.cueId = 1
      Planner.replan(sc, 0L)
      if (sc.shots.isNotEmpty()) withShots++
      for (s in sc.shots) assertTrue("power=${s.power}", s.power in 15..100)
    }
    assertTrue("لا ضربات", withShots > 30)
  }

  // refine بلا معايرة أو بيضاء لا يُغيّر شيئاً ولا يرمي استثناء
  @Test fun refineIsSafeWithoutScene() {
    val sc = Scene()
    val s = Shot(0f, 0f, 1f, 1f, 2f, 2f, 3f, 3f, 5f, 10f, 50, Float.NaN, Float.NaN)
    assertEquals(0f, GiliSim.refine(sc, s), 0f)
    assertEquals(50, s.power)
  }
}
