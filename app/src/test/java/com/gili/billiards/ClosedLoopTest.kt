package com.gili.billiards
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.*

// اختبارات حلقة مغلقة: نخطّط ضربة بـ Planner ثم «ننفّذها» عبر Geo.trace/Planner.buildAim ونتحقق أن الكرة تدخل الجيب فعلاً،
// بدل الاكتفاء باختبار قطع الهندسة منفردة. كل المشاهد مولَّدة ببذرة ثابتة فالنتائج قابلة للتكرار.
class ClosedLoopTest {
  @After fun reset() { Physics.eN = 1f; Physics.clearSamples() }

  private val W = 2400; private val H = 1080
  private fun table(scale: Float = 1f): Scene {
    val w = (W * scale).toInt(); val h = (H * scale).toInt()
    val cal = TableCalibrator.build(w, h, TableCalibrator.prior(w, h))
    val sq = 0.7071f
    val ax = floatArrayOf(-sq, 0f, sq, -sq, 0f, sq); val ay = floatArrayOf(-sq, -1f, -sq, sq, 1f, sq)
    val pk = (0 until 6).map { Pk(cal.pk[2 * it], cal.pk[2 * it + 1], ax[it], ay[it], if (it % 3 == 1) 0.7f else 0.8f) }
    return Scene().also { it.setTable(cal, pk, 24.8f * scale) }
  }

  // مشهد عشوائي: بيضاء + n كرات مصمتة داخل حدود المراكز، بلا تداخل
  private fun randomScene(rnd: Random, n: Int, scale: Float = 1f): Scene {
    val sc = table(scale)
    val pts = ArrayList<Pair<Float, Float>>()
    while (pts.size < n + 1) {
      val x = sc.lx + rnd.nextFloat() * (sc.hx - sc.lx); val y = sc.ly + rnd.nextFloat() * (sc.hy - sc.ly)
      if (pts.all { hypot(it.first - x, it.second - y) > 3.2f * sc.r }) pts.add(x to y)
    }
    for ((i, p) in pts.withIndex()) {
      val t = Track(i + 1, p.first, p.second, if (i == 0) Analyzer.T_CUE else Analyzer.T_SOLID, if (i == 0) 1f else 0f)
      t.confirmed = true; sc.tracks.add(t)
    }
    sc.cueId = 1
    return sc
  }

  private fun execute(sc: Scene, s: Shot): AimRes {
    val cue = sc.cue()!!
    val ang = atan2((s.gy - cue.y).toDouble(), (s.gx - cue.x).toDouble())
    val others = sc.tracks.filter { it.id != cue.id }.map { Ball(it.x, it.y, sc.r, it.type, it.sc) }
    return Planner.buildAim(ang, cue.x, cue.y, others, sc.lx, sc.hx, sc.ly, sc.hy, sc.r, sc.pockets.map { it.x to it.y })
  }

  // كل ضربة مخطَّطة (مباشرة) تُدخل الهدف فعلاً عند تنفيذها بالتصويب المثالي
  @Test fun plannedDirectShotsPocketTheTarget() {
    val rnd = Random(11)
    var shots = 0; var pocketed = 0; val bad = ArrayList<String>()
    for (trial in 0 until 150) {
      val sc = randomScene(rnd, 2 + rnd.nextInt(5))
      Planner.replan(sc, 0L)
      for (s in sc.shots) {
        if (!s.bx.isNaN()) continue
        shots++
        val ar = execute(sc, s)
        val hitTarget = ar.obj.size >= 4 && hypot(ar.obj[0] - s.tx, ar.obj[1] - s.ty) < 0.5f && abs(ar.gx - s.gx) < 0.5f && abs(ar.gy - s.gy) < 0.5f
        if (hitTarget && ar.objPocket) pocketed++ else bad.add("trial=$trial hit=$hitTarget pocket=${ar.objPocket}")
      }
    }
    assertTrue("لا ضربات مباشرة", shots > 100)
    assertEquals("ضربات لم تُدخل: ${bad.take(5)}", shots, pocketed)
  }

  // ضربات الجدار (ارتداد) تُدخل الهدف أيضاً، بمعامل ارتداد غير مثالي
  @Test fun plannedBankShotsPocketTheTarget() {
    for (e in floatArrayOf(1f, 0.92f)) {
      Physics.eN = e
      val rnd = Random(23)
      var banks = 0; var ok = 0
      for (trial in 0 until 300) {
        val sc = randomScene(rnd, 1 + rnd.nextInt(2))
        // تخطيط ضربات الجدار فقط: الضربة المباشرة تحجبها، فنُبقي كرتين لنقلّل المباشر
        Planner.replan(sc, 0L)
        for (s in sc.shots) {
          if (s.bx.isNaN()) continue
          banks++
          val ar = execute(sc, s)
          if (ar.obj.size >= 4 && hypot(ar.obj[0] - s.tx, ar.obj[1] - s.ty) < 0.5f && ar.objPocket) ok++
        }
      }
      if (banks > 0) assertEquals("e=$e banks=$banks", banks, ok)
    }
  }

  // الدقة تحت الضجيج: نخطّط بقراءات مضطربة (نحو نصف بكسل في المراكز) وننفّذ على الواقع. نسبة النجاح تُقاس ولا تنخفض عن حدّ.
  @Test fun noisyPerceptionStillPockets() {
    val rnd = Random(5)
    var total = 0; var ok = 0
    for (trial in 0 until 200) {
      val truth = randomScene(rnd, 3)
      val noisy = table()
      for (t in truth.tracks) {
        val n = Track(t.id, t.x + (rnd.nextGaussian() * 0.5).toFloat(), t.y + (rnd.nextGaussian() * 0.5).toFloat(), t.type, t.sc)
        n.confirmed = true; noisy.tracks.add(n)
      }
      noisy.cueId = 1
      Planner.replan(noisy, 0L)
      val s = noisy.shots.firstOrNull { it.bx.isNaN() } ?: continue
      total++
      val ar = execute(truth, s)
      val tgt = truth.tracks.firstOrNull { hypot(it.x - s.tx, it.y - s.ty) < 3f }
      if (tgt != null && ar.obj.size >= 4 && hypot(ar.obj[0] - tgt.x, ar.obj[1] - tgt.y) < 0.5f && ar.objPocket) ok++
    }
    assertTrue("عيّنات قليلة: $total", total > 100)
    val rate = ok.toFloat() / total
    println("noisy pocket rate = ${"%.3f".format(rate)} ($ok/$total)")
    assertTrue("نسبة النجاح تحت الضجيج $rate", rate >= 0.85f)
  }

  // نفس المشهد بدقة نصفية يعطي نفس الضربات (المفاتيح) وإحداثيات مكافئة: الدقة لا تغيّر القرار
  @Test fun planningIsResolutionInvariant() {
    val rnd = Random(77)
    for (trial in 0 until 40) {
      val a = randomScene(rnd, 4)
      val b = table(0.5f)
      for (t in a.tracks) { val n = Track(t.id, t.x * 0.5f, t.y * 0.5f, t.type, t.sc); n.confirmed = true; b.tracks.add(n) }
      b.cueId = 1
      Planner.replan(a, 0L); Planner.replan(b, 0L)
      assertEquals("trial=$trial", a.shots.map { it.key }, b.shots.map { it.key })
      for (i in a.shots.indices) {
        assertEquals(a.shots[i].gx * 0.5f, b.shots[i].gx, 0.6f)
        assertEquals(a.shots[i].gy * 0.5f, b.shots[i].gy, 0.6f)
      }
    }
  }

  // الكرة الشبحية دقيقة: البيضاء عند التماس تبعد 2r عن مركز الهدف، وخط المركزين يمرّ بالجيب (عند نقطة التصويب المختارة)
  @Test fun ghostBallAlignsTargetWithPocketPoint() {
    val rnd = Random(3)
    for (trial in 0 until 80) {
      val sc = randomScene(rnd, 3)
      Planner.replan(sc, 0L)
      for (s in sc.shots) {
        if (!s.bx.isNaN()) continue
        assertEquals(2f * sc.r, hypot(s.tx - s.gx, s.ty - s.gy), 0.05f)
        // ثلاثية (الشبحية، الهدف، نقطة الجيب) على استقامة واحدة
        val cross = (s.tx - s.gx) * (s.py - s.ty) - (s.ty - s.gy) * (s.px - s.tx)
        val len = hypot(s.px - s.tx, s.py - s.ty)
        assertEquals(0f, cross / (2f * sc.r * len), 1e-3f)
      }
    }
  }
}
