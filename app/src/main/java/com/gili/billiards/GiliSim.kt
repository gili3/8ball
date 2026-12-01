package com.gili.billiards
import kotlin.math.*

// محاكاة فيزياء مختصرة للطاولة (بالمتر؛ الطاولة 2.54 م عرضاً) مقتبسة من نواة gili-ai ومضبوطة بالقيم القياسية.
// تُستعمل لتقييم أفضل الضربات المقترحة هندسياً: هل تدخل الكرة فعلاً؟ هل تدخل البيضاء الجيب؟ وأين تقف البيضاء (جودة الضربة التالية)،
// ثم تختار القوة الأنسب. الاقتراح الهندسي (Planner) يبقى الأساس، والمحاكاة تُرتّب وتضبط القوة فقط.
object GiliSim {
  // ثوابت الفيزياء (من الأرقام القياسية: ارتداد كرة-كرة 0.92–0.98، دحرجة 0.005–0.015)
  const val E_BALL = 0.95           // معامل ارتداد كرة-كرة
  const val E_RAIL_DOC = 0.80       // كرة-حافة القياسي (0.75–0.85)؛ المستعمَل فعلاً هو المقيس من اللعبة Physics.eN
  const val MU_ROLL = 0.01          // احتكاك الدحرجة → تباطؤ = MU×g
  const val G = 9.81
  const val MU_BALL = 0.05          // احتكاك كرة-كرة (0.03–0.08): يسحب الهدف 1°–3° عن الخط النظري (Throw)
  const val STOP_V = 0.01           // عتبة التوقف (0.01–0.05 م/ث)
  const val DT = 0.002
  const val MAX_T = 12.0
  const val POCKET_CAP = 2.9        // نصف قطر التقاط الجيب (×نصف قطر الكرة) حول مركز الجيب كما تحدده المعايرة
  const val M_PER_IN = 0.0254
  @Volatile var speedAt100 = 5.0    // سرعة العصا (م/ث) عند قوة 100% — تُعايَر من Prefs.speedAt100 حسب عصاك
  val LEVELS = doubleArrayOf(1.0, 0.7, 1.3)   // نجرّب القوة المقترحة ثم أخف وأقوى

  class Table(val L: Double, val W: Double, val R: Double, val px: DoubleArray, val py: DoubleArray)
  class Out(val x: DoubleArray, val y: DoubleArray, val gone: BooleanArray, val potted: BooleanArray, val first: Int)

  private fun segDist(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
    val abx = bx - ax; val aby = by - ay
    val l = max(abx * abx + aby * aby, 1e-12)
    val t = (((px - ax) * abx + (py - ay) * aby) / l).coerceIn(0.0, 1.0)
    return hypot(px - (ax + t * abx), py - (ay + t * aby))
  }

  // يحاكي ضربة: الكرة 0 = البيضاء. alive[i] = false للكرات غير الموجودة. يرجع المواضع النهائية والكرات المُدخَلة.
  fun simulate(t: Table, x0: DoubleArray, y0: DoubleArray, alive: BooleanArray, angle: Double, speed: Double, rail: Double, railY: Double = rail): Out {
    val n = x0.size
    val x = x0.copyOf(); val y = y0.copyOf()
    val vx = DoubleArray(n); val vy = DoubleArray(n)
    val gone = BooleanArray(n) { !alive[it] }
    val potted = BooleanArray(n)
    vx[0] = speed * cos(angle); vy[0] = speed * sin(angle)
    val r = t.R
    val decel = MU_ROLL * G
    val cap = POCKET_CAP * r; val cap2 = cap * cap
    val mouth = Geo.POCKET_REACH.toDouble() * r; val mouth2 = mouth * mouth
    var first = -1
    var time = 0.0
    var firstStep = true
    while (time < MAX_T) {
      var moving = false
      for (i in 0 until n) {
        if (gone[i]) continue
        if (!firstStep && vx[i] == 0.0 && vy[i] == 0.0) continue
        x[i] += vx[i] * DT; y[i] += vy[i] * DT
        val s = hypot(vx[i], vy[i])
        if (s > 0.0) {
          val s2 = s - decel * DT
          if (s2 < STOP_V) { vx[i] = 0.0; vy[i] = 0.0 }
          else { vx[i] *= s2 / s; vy[i] *= s2 / s; moving = true }
        }
        var inMouth = false
        for (p in t.px.indices) {
          val dx = x[i] - t.px[p]; val dy = y[i] - t.py[p]
          val d2 = dx * dx + dy * dy
          if (d2 < cap2) { gone[i] = true; potted[i] = true; vx[i] = 0.0; vy[i] = 0.0; break }
          if (d2 < mouth2) inMouth = true
        }
        if (gone[i] || inMouth) continue   // في فم الجيب لا نُصادم الحافة (الكرة تمرّ للجيب)
        if (x[i] < r) { x[i] = r; if (vx[i] < 0.0) vx[i] = -rail * vx[i] }
        if (x[i] > t.L - r) { x[i] = t.L - r; if (vx[i] > 0.0) vx[i] = -rail * vx[i] }
        if (y[i] < r) { y[i] = r; if (vy[i] < 0.0) vy[i] = -railY * vy[i] }
        if (y[i] > t.W - r) { y[i] = t.W - r; if (vy[i] > 0.0) vy[i] = -railY * vy[i] }
      }
      for (i in 0 until n) {
        if (gone[i]) continue
        for (j in i + 1 until n) {
          if (gone[j]) continue
          if (vx[i] == 0.0 && vy[i] == 0.0 && vx[j] == 0.0 && vy[j] == 0.0) continue
          val dx = x[j] - x[i]; val dy = y[j] - y[i]; val d2 = dx * dx + dy * dy
          if (d2 >= 4.0 * r * r || d2 == 0.0) continue
          val d = sqrt(d2); val nx = dx / d; val ny = dy / d
          val vrel = (vx[i] - vx[j]) * nx + (vy[i] - vy[j]) * ny
          if (vrel > 0.0) {
            val imp = (1.0 + E_BALL) / 2.0 * vrel
            vx[i] -= imp * nx; vy[i] -= imp * ny; vx[j] += imp * nx; vy[j] += imp * ny
            // احتكاك الاصطدام: يلغي جزءاً من السرعة المماسّية (حدّه μ×الدفعة العمودية) فينحرف الهدف قليلاً (Throw)
            val tgx = -ny; val tgy = nx
            val vt = (vx[i] - vx[j]) * tgx + (vy[i] - vy[j]) * tgy
            val jt = (vt / 2.0).coerceIn(-MU_BALL * imp, MU_BALL * imp)
            vx[i] -= jt * tgx; vy[i] -= jt * tgy; vx[j] += jt * tgx; vy[j] += jt * tgy
            if (first < 0 && i == 0) first = j
            moving = true
          }
          val ov = (2.0 * r - d) / 2.0
          x[i] -= nx * ov; y[i] -= ny * ov; x[j] += nx * ov; y[j] += ny * ov
        }
      }
      firstStep = false
      if (!moving) break
      time += DT
    }
    return Out(x, y, gone, potted, first)
  }

  // جودة الطاولة للضربة التالية من موضع البيضاء (cx,cy): أفضل ضربة نظيفة + مكافأة صغيرة لكل خيار (كما في gili_core)
  fun quality(t: Table, x: DoubleArray, y: DoubleArray, gone: BooleanArray, legal: BooleanArray, cx: Double, cy: Double): Double {
    var best = -2.0; var cnt = 0
    val r = t.R
    for (b in 1 until x.size) {
      if (gone[b] || !legal[b]) continue
      for (p in t.px.indices) {
        val ux0 = t.px[p] - x[b]; val uy0 = t.py[p] - y[b]
        val d2 = hypot(ux0, uy0); if (d2 < 1e-9) continue
        val ux = ux0 / d2; val uy = uy0 / d2
        val gx = x[b] - ux * 2.0 * r; val gy = y[b] - uy * 2.0 * r
        val vx = gx - cx; val vy = gy - cy; val d1 = hypot(vx, vy); if (d1 < 1e-6) continue
        val cs = (vx * ux + vy * uy) / d1
        if (cs < 0.25 || gx < r || gx > t.L - r || gy < r || gy > t.W - r) continue
        var ok = true
        for (k in 1 until x.size) {
          if (k == b || gone[k]) continue
          if (segDist(x[k], y[k], cx, cy, gx, gy) < 2.0 * r * 0.98 ||
              segDist(x[k], y[k], x[b], y[b], t.px[p], t.py[p]) < 2.0 * r * 0.98) { ok = false; break }
        }
        if (!ok) continue
        cnt++
        best = max(best, cs * 2.0 - (d1 + d2))
      }
    }
    return if (cnt > 0) best + 0.1 * min(cnt, 5) else -2.0
  }

  private fun legal(group: Int, type: Int): Boolean = when (group) {
    1 -> type == Analyzer.T_SOLID
    2 -> type == Analyzer.T_STRIPE
    3 -> type == Analyzer.T_EIGHT
    else -> type != Analyzer.T_EIGHT
  }

  private fun q4(v: Double): Double = Math.round(v * 10000.0) / 10000.0   // تقريب يثبّت النتيجة بين الدقّات

  // يقيّم ضربة هندسية بالمحاكاة بثلاث قوى، يضبط s.power على الأفضل، ويرجع علاوة ترتيب (تُضاف لدرجة Planner).
  // لا يُغيّر شيئاً (يرجع 0) إن لم تتوفر معايرة أو كان المشهد كبيراً.
  fun refine(sc: Scene, s: Shot): Float {
    try {
      val cal = sc.cal ?: return 0f
      val cue = sc.cue() ?: return 0f
      if (sc.r <= 0f || sc.pockets.size != 6) return 0f
      val tracks = sc.tracks.filter { it.confirmed && it.id != cue.id }
      if (tracks.isEmpty() || tracks.size > 15) return 0f
      val ti = tracks.indexOfFirst { it.id == s.key / 100 }
      if (ti < 0) return 0f
      val tm = TableMap(cal, sc.r)
      val m = M_PER_IN
      val n = tracks.size + 1
      val x = DoubleArray(n); val y = DoubleArray(n)
      x[0] = q4(tm.u(cue.x) * m); y[0] = q4(tm.v(cue.y) * m)
      for (k in tracks.indices) { x[k + 1] = q4(tm.u(tracks[k].x) * m); y[k + 1] = q4(tm.v(tracks[k].y) * m) }
      val px = DoubleArray(6) { q4(tm.u(sc.pockets[it].x) * m) }
      val py = DoubleArray(6) { q4(tm.v(sc.pockets[it].y) * m) }
      val table = Table(100.0 * m, tm.heightIn * m, tm.ballRadiusIn * m, px, py)
      val alive = BooleanArray(n) { true }
      val lg = BooleanArray(n) { it > 0 && legal(sc.group, tracks[it - 1].type) }
      val angle = atan2((s.gy - cue.y).toDouble(), (s.gx - cue.x).toDouble())
      val rail = Physics.eFor(true).toDouble().coerceIn(0.5, 1.0); val railY = Physics.eFor(false).toDouble().coerceIn(0.5, 1.0)
      val tIdx = ti + 1
      fun evalAt(pw: Int, ang: Double): DoubleArray {
        val o = simulate(table, x, y, alive, ang, pw / 100.0 * speedAt100, rail, railY)
        var v = 0.0
        val cueP = o.gone[0]
        if (cueP) v -= 8.0
        if (o.potted[tIdx]) v += 10.0
        for (i in 1 until n) {
          if (i == tIdx || !o.potted[i]) continue
          val tp = tracks[i - 1].type
          if (tp == Analyzer.T_EIGHT) v -= 20.0
          else if (tp == Analyzer.T_UNKNOWN) v -= 1.0
          else if (legal(sc.group, tp)) v += 1.5
          else v -= 3.0
        }
        if (o.potted[tIdx] && !cueP) v += 3.0 + quality(table, o.x, o.y, o.gone, lg, o.x[0], o.y[0])
        return doubleArrayOf(v, if (cueP) 1.0 else 0.0, if (o.potted[tIdx]) 1.0 else 0.0)
      }
      var bestV = -1e9; var bestPw = s.power; var bestCue = false; var bestHit = false
      for (f in LEVELS) {
        val pw = (s.power * f).toInt().coerceIn(15, 100)
        val e = evalAt(pw, angle)
        if (e[0] > bestV + 0.05) { bestV = e[0]; bestPw = pw; bestCue = e[1] > 0.5; bestHit = e[2] > 0.5 }
      }
      // تعويض الانحراف (Throw): إن لم تدخل الكرة بالتصويب المثالي نجرّب إزاحة صغيرة يميناً/يساراً ونُبقي ما ينجح
      var adj = 0.0
      if (!bestHit && s.cut >= 10f) {
        val delta = min(MU_BALL, 0.5 * tan(Math.toRadians(s.cut.toDouble())))
        val dist = hypot((tm.u(s.gx) - tm.u(cue.x)).toDouble(), (tm.v(s.gy) - tm.v(cue.y)).toDouble()) * m
        if (dist > 1e-6) {
          val sh = 2.0 * table.R * delta / dist
          for (sg in doubleArrayOf(1.0, -1.0)) {
            val e = evalAt(bestPw, angle + sg * sh)
            if (e[0] > bestV + 0.05) { bestV = e[0]; bestCue = e[1] > 0.5; adj = sg * sh }
          }
        }
      }
      s.throwAdj = adj
      s.power = bestPw
      if (bestCue) s.scratch = true
      var bonus = (0.15 * bestV).toFloat()
      // النموذج المدرَّب على بياناتك (إن وُجد): احتمال النجاح الفعلي يرفع/يخفض الترتيب
      if (ShotModel.loaded) bonus += (2.0 * (ShotModel.prob(ShotModel.features(tm, s)) - 0.5)).toFloat()
      return bonus.coerceIn(-3f, 3f)
    } catch (e: Exception) {
      Diag.e("GiliSim.bonus", e)
      return 0f
    }
  }
}
