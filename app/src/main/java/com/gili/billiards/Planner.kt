package com.gili.billiards
import kotlin.math.*

// يحسب الضربات وخط التصويب من المشهد الدائم (هندسة فقط، بلا معالجة صور) فيُستدعى عند أي تغيّر بسرعة
object Planner {
  fun targets(sc: Scene): List<Track> {
    val o = sc.tracks.filter { it.confirmed && it.id != sc.cueId }
    // اختيار يدوي: كرة واحدة بغض النظر عن تصنيفها (إن اختفت الكرة نعود للتلقائي)
    if (sc.manualTarget >= 0) {
      val m = o.firstOrNull { it.id == sc.manualTarget }
      if (m != null) return listOf(m)
      sc.manualTarget = -1
    }
    return when (sc.group) {
      1 -> o.filter { it.type == Analyzer.T_SOLID }
      2 -> o.filter { it.type == Analyzer.T_STRIPE }
      3 -> o.filter { it.type == Analyzer.T_EIGHT }
      else -> o.filter { it.type != Analyzer.T_EIGHT }
    }
  }

  fun balls(sc: Scene): List<Ball> = sc.tracks.filter { it.confirmed }.map { Ball(it.x, it.y, sc.r, it.type, it.sc) }

  // هل يبلغ مركز الكرة المنطلق من (sx,sy) نحو نقطة الجيب (px,py) فمَّ الجيب قبل أن يخرج من مستطيل مراكز الكرات؟
  // نقطة خروجه من المستطيل (أي لحظة ملامسة الحافة) يجب ألا تبعد عن الجيب أكثر من Geo.POCKET_REACH×r — نفس معيار Geo.trace.
  fun reachesMouth(sx: Float, sy: Float, px: Float, py: Float, lx: Float, hx: Float, ly: Float, hy: Float, r: Float): Boolean {
    val dx = px - sx; val dy = py - sy; val dl = hypot(dx, dy)
    if (dl < 1e-3f) return true
    val ux = dx / dl; val uy = dy / dl
    var t = Float.MAX_VALUE
    if (ux > 1e-6f) t = min(t, (hx - sx) / ux) else if (ux < -1e-6f) t = min(t, (lx - sx) / ux)
    if (uy > 1e-6f) t = min(t, (hy - sy) / uy) else if (uy < -1e-6f) t = min(t, (ly - sy) / uy)
    if (t < 0f) t = 0f
    if (t >= dl) return true
    return hypot(px - (sx + ux * t), py - (sy + uy * t)) <= Geo.POCKET_REACH * r
  }

  // يعيد حساب الضربات + خط التصويب، ويُبقي الاختيار الحالي إن بقيت الضربة صالحة
  fun replan(sc: Scene, now: Long) {
    val cue = sc.cue()
    sc.noShot = ""
    if (cue == null || sc.r <= 0f || sc.pockets.isEmpty()) { sc.shots = emptyList(); return }
    val r = sc.r; val W = (sc.cal?.let { it.r - it.l } ?: 1000f)
    val cx = cue.x; val cy = cue.y
    val others = sc.tracks.filter { it.confirmed && it.id != cue.id }
    val lx = sc.lx; val hx = sc.hx; val ly = sc.ly; val hy = sc.hy
    val out = ArrayList<Pair<Float, Shot>>()
    val eXv = Physics.eFor(true); val eYv = Physics.eFor(false)   // معامل الارتداد لكل محور (المقيس من اللعبة)
    for (t in targets(sc)) {
      val tx = t.x; val ty = t.y
      for ((pi, p0) in sc.pockets.withIndex()) {
       // نجرّب خمس نقاط عرضية داخل فم الجيب (لا مركزه فقط) ونُبقي الأفضل لكل (هدف+جيب+جدار)
       val lat = if (pi % 3 == 1) 0.40f * r else 0.55f * r
       for (oi in -2..2) {
        val off = oi * 0.5f
        val p = Pk(p0.x - p0.ay * lat * off, p0.y + p0.ax * lat * off, p0.ax, p0.ay, p0.minQ)
        for (wl in 0..4) {
          var ax = p.x; var ay = p.y
          if (wl == 1) ax = Physics.unfold(p.x, lx, eXv)
          if (wl == 2) ax = Physics.unfold(p.x, hx, eXv)
          if (wl == 3) ay = Physics.unfold(p.y, ly, eYv)
          if (wl == 4) ay = Physics.unfold(p.y, hy, eYv)
          val dl = hypot(ax - tx, ay - ty); if (dl < 1f) continue
          val ux = (ax - tx) / dl; val uy = (ay - ty) / dl
          var bx = Float.NaN; var by = Float.NaN
          if (wl > 0) {
            val den = if (wl <= 2) ax - tx else ay - ty
            if (abs(den) < 1e-3f) continue
            val k = when (wl) { 1 -> (lx - tx) / den; 2 -> (hx - tx) / den; 3 -> (ly - ty) / den; else -> (hy - ty) / den }
            if (k.isNaN() || k <= 0.02f || k >= 0.98f) continue
            bx = tx + (ax - tx) * k; by = ty + (ay - ty) * k
          }
          val ex1 = if (wl == 0) p.x - tx else p.x - bx
          val ey1 = if (wl == 0) p.y - ty else p.y - by
          val el = hypot(ex1, ey1); if (el < 1f) continue
          val q = (ex1 / el) * p.ax + (ey1 / el) * p.ay
          if (q < p.minQ) continue
          // الخط يجب أن يبلغ فم الجيب قبل أن يصطدم بالجدار (دخول ضحل جداً يرتطم بالحافة بعيداً عن الجيب)
          if (!reachesMouth(if (wl == 0) tx else bx, if (wl == 0) ty else by, p.x, p.y, lx, hx, ly, hy, r)) continue
          val gx = tx - ux * 2 * r; val gy = ty - uy * 2 * r
          if (gx < lx || gx > hx || gy < ly || gy > hy) continue
          val vl = hypot(gx - cx, gy - cy); if (vl < 1f) continue
          val cos = ((gx - cx) * ux + (gy - cy) * uy) / vl
          if (cos < 0.5f) continue
          var ok = true
          for (o in others) {
            if (o.id == t.id) continue
            val hit = Geo.seg(o.x, o.y, cx, cy, gx, gy) < 2f * r ||
              (if (wl == 0) Geo.seg(o.x, o.y, tx, ty, p.x, p.y) < 2f * r
               else Geo.seg(o.x, o.y, tx, ty, bx, by) < 2f * r || Geo.seg(o.x, o.y, bx, by, p.x, p.y) < 2f * r)
            if (hit) { ok = false; break }
          }
          if (!ok) continue
          val sco = cos * 2 - (vl + dl) / W - (if (wl > 0) 0.6f else 0f) + 0.5f * q - 0.12f * abs(off)
          val pw = (30 + 70 * (vl + dl) / (1.5f * W) + (if (wl > 0) 10 else 0)).toInt().coerceIn(20, 100)
          val s = Shot(cx, cy, gx, gy, tx, ty, p.x, p.y, r,
            Math.toDegrees(acos(cos.toDouble().coerceIn(-1.0, 1.0))).toFloat(), pw, bx, by)
          s.key = shotKey(t.id, pi, wl); s.pocketIdx = pi; s.wall = wl
          out.add(sco to s)
        }
       }
      }
    }
    run {
      val best = HashMap<Int, Pair<Float, Shot>>()
      for (c in out) { val k = c.second.key; val b = best[k]; if (b == null || c.first > b.first) best[k] = c }
      out.clear(); out.addAll(best.values)
    }
    // نوع المسار: تلقائي (مباشر إن وُجد وإلا ارتداد) • مباشر فقط • ارتداد (جدار) فقط — حسب اختيارك
    val direct = out.filter { it.second.bx.isNaN() }
    val banks = out.filter { !it.second.bx.isNaN() }
    val pool = when (sc.routeMode) {
      1 -> direct
      2 -> banks
      else -> if (direct.isNotEmpty()) direct else out
    }
    sc.noShot = when {
      pool.isNotEmpty() -> ""
      sc.routeMode == 1 && banks.isNotEmpty() -> "لا مسار مباشر لهذه الكرة — جرّب «ارتداد»"
      sc.routeMode == 2 && direct.isNotEmpty() -> "لا مسار بارتداد لهذه الكرة — جرّب «مباشر»"
      else -> ""
    }
    val pkp = sc.pockets.map { it.x to it.y }
    val oballs = others.map { Ball(it.x, it.y, r, it.type, it.sc) }
    // اتجاه البيضاء بعد الاصطدام (بلا دوران) + هل تدخل جيباً (خطأ)
    fun fill(s: Shot) {
      val nx0 = s.tx - s.gx; val ny0 = s.ty - s.gy; val nl = hypot(nx0, ny0)
      val vx0 = s.gx - s.cx; val vy0 = s.gy - s.cy; val vl = hypot(vx0, vy0)
      if (nl < 1e-3f || vl < 1e-3f) return
      val nx = nx0 / nl; val ny = ny0 / nl; val vx = vx0 / vl; val vy = vy0 / vl
      val dot = vx * nx + vy * ny
      val qx = vx - dot * nx; val qy = vy - dot * ny; val qm = hypot(qx, qy)
      if (qm > 0.08f) {
        val t0 = oballs.firstOrNull { hypot(it.x - s.tx, it.y - s.ty) < 0.5f }
        val rr = Geo.trace(s.gx, s.gy, qx / qm, qy / qm, lx, hx, ly, hy, r, oballs, t0, pkp, 0)
        s.after = Geo.arr(rr.pts); s.scratch = rr.pocket
      }
    }
    // أفضل 10 ضربات نحسب لها مسار البيضاء، ونُنزل رتبة ما تُدخل البيضاء في جيب
    val byScore = pool.sortedByDescending { it.first }
    // أفضل 4 ضربات تُقيَّم بمحاكاة الفيزياء (دخول الهدف، سكراتش، موضع البيضاء) فتُعدَّل رتبتها وقوتها
    val top = byScore.take(10).mapIndexed { i, (sco, s) ->
      fill(s)
      var v = sco - (if (s.scratch) 1.2f else 0f)
      if (i < 4) v += GiliSim.refine(sc, s)
      v to s
    }.sortedByDescending { it.first }
    val sorted = top + byScore.drop(10)
    // أفضل ضربة لكل كرة هدف أولاً (تنويع)، ثم الباقي — حتى 3
    val pick = ArrayList<Shot>(); val seenT = HashSet<Int>()
    for ((_, s) in sorted) { val tid = s.key / 100; if (seenT.add(tid)) pick.add(s); if (pick.size == 3) break }
    for ((_, s) in sorted) { if (pick.size >= 3) break; if (pick.none { it.key == s.key }) pick.add(s) }
    // الضربة المحدَّدة سابقاً: إن بقيت صالحة نُبقيها حتى لو لم تدخل أفضل 3
    val keep = sorted.firstOrNull { it.second.key == sc.selKey }?.second
    if (keep != null && pick.none { it.key == keep.key }) { if (pick.size >= 3) pick.removeAt(pick.size - 1); pick.add(keep) }
    for (s in pick) if (s.after.isEmpty()) fill(s)
    sc.shots = pick
    if (pick.none { it.key == sc.selKey }) sc.selKey = pick.firstOrNull()?.key ?: -1
    refreshAim(sc, now)
  }

  // الكرة التي يشير إليها خط التصويب الحيّ من اللعبة الآن (أول كرة يصطدم بها) — معرّفها أو -1
  fun aimedBall(sc: Scene): Int {
    if (!sc.aimIsLive || sc.r <= 0f) return -1
    val ar = sc.aimRes ?: return -1
    if (ar.obj.size < 2 || ar.gx.isNaN()) return -1
    var bid = -1; var bd = Float.MAX_VALUE
    for (t in sc.tracks) {
      if (!t.confirmed || t.id == sc.cueId) continue
      val d = hypot(t.x - ar.obj[0], t.y - ar.obj[1])
      if (d < bd) { bd = d; bid = t.id }
    }
    return if (bid >= 0 && bd <= 0.6f * sc.r) bid else -1
  }

  // زاوية سقوط الكرة الهدف على الجدار (درجات عن عمود الجدار) لضربة ارتداد؛ NaN للمباشرة
  fun bankAngle(s: Shot): Float {
    if (s.bx.isNaN()) return Float.NaN
    val dx = abs(s.bx - s.tx); val dy = abs(s.by - s.ty)
    if (dx < 1e-3f && dy < 1e-3f) return Float.NaN
    val vertical = s.wall == 1 || s.wall == 2     // جدار يسار/يمين: عموده محور x
    val deg = if (vertical) atan2(dy, dx) else atan2(dx, dy)
    return Math.toDegrees(deg.toDouble()).toFloat()
  }

  fun wallName(w: Int): String = when (w) { 1 -> "الأيسر"; 2 -> "الأيمن"; 3 -> "العلوي"; 4 -> "السفلي"; else -> "" }

  // خط اتجاه البيضاء: الزاوية الحية من اللعبة، وإلا الأخيرة المحفوظة، وإلا اتجاه الضربة المحدَّدة — فلا يختفي أبداً
  fun refreshAim(sc: Scene, now: Long) {
    val cue = sc.cue()
    if (cue == null || sc.r <= 0f) { sc.aimRes = null; return }
    var ang = sc.aimAngle
    var live = sc.aimIsLive
    if (ang.isNaN()) {
      val s = sc.selShot()
      if (s != null) { ang = atan2(s.gy - cue.y, s.gx - cue.x); live = false }
    }
    if (ang.isNaN()) { sc.aimRes = null; return }
    val others = sc.tracks.filter { it.confirmed && it.id != cue.id }.map { Ball(it.x, it.y, sc.r, it.type, it.sc) }
    sc.aimRes = buildAim(ang.toDouble(), cue.x, cue.y, others, sc.lx, sc.hx, sc.ly, sc.hy, sc.r, sc.pockets.map { it.x to it.y })
    sc.aimIsLive = live
  }

  fun buildAim(ang: Double, cx0: Float, cy0: Float, others: List<Ball>, lx: Float, hx: Float, ly: Float, hy: Float,
               r: Float, pk: List<Pair<Float, Float>>): AimRes {
    val ux = cos(ang).toFloat(); val uy = sin(ang).toFloat()
    val rs = Geo.trace(cx0, cy0, ux, uy, lx, hx, ly, hy, r, others, null, pk, 3)
    var obj = FloatArray(0); var cuep = FloatArray(0)
    var scratch = rs.pocket; var objPocket = false
    var gx = Float.NaN; var gy = Float.NaN
    val h = rs.hit
    if (h != null) {
      gx = rs.gx; gy = rs.gy
      val nx0 = h.x - gx; val ny0 = h.y - gy; val nl = hypot(nx0, ny0)
      if (nl > 1e-3f) {
        val nx = nx0 / nl; val ny = ny0 / nl
        val ro = Geo.trace(h.x, h.y, nx, ny, lx, hx, ly, hy, r, others, h, pk, 1)
        obj = Geo.arr(ro.pts); objPocket = ro.pocket
        val dot = ux * nx + uy * ny
        val qx = ux - dot * nx; val qy = uy - dot * ny; val qm = hypot(qx, qy)
        if (qm > 0.08f) {
          val rc = Geo.trace(gx, gy, qx / qm, qy / qm, lx, hx, ly, hy, r, others, h, pk, 0)
          cuep = Geo.arr(rc.pts); scratch = rc.pocket
        }
      }
    }
    return AimRes(Geo.arr(rs.pts), Geo.arr(rs.bnc), gx, gy, r, obj, cuep, scratch, objPocket)
  }
}
