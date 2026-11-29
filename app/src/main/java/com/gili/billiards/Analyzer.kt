package com.gili.billiards
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.*

class Shot(val cx: Float, val cy: Float, val gx: Float, val gy: Float, val tx: Float, val ty: Float,
           val px: Float, val py: Float, val r: Float, val cut: Float, val power: Int, val bx: Float, val by: Float)
// pts = مواقع كل الكرات (x,y بالبكسل) لمعرفة هل استقرت الكرات
// كرة على الشاشة (بكسلات حقيقية): النوع 0 مجهول، 1 مصمتة، 2 مخططة، 3 سوداء (8)، 4 بيضاء
class Ball(var x: Float, var y: Float, var r: Float, var type: Int, var sc: Float)
// aim = زاوية خط التصويب الذي تعرضه اللعبة (راديان) أو NaN إن لم يُوجد
class Analysis(val shots: List<Shot>, val msg: String, val pts: FloatArray = FloatArray(0), val r: Float = 0f,
               val balls: List<Ball> = emptyList(), val aim: Float = Float.NaN)
// نسخة بالدقة الكاملة من إطار الشاشة (RGBA)
class Full(val raw: ByteArray, val rs: Int, val ps: Int, val w: Int, val h: Int, val idx: Int) {
  fun px(x: Int, y: Int): Int {
    val xx = if (x < 0) 0 else if (x >= w) w - 1 else x
    val yy = if (y < 0) 0 else if (y >= h) h - 1 else y
    val o = yy * rs + xx * ps
    return ((raw[o].toInt() and 255) shl 16) or ((raw[o + 1].toInt() and 255) shl 8) or (raw[o + 2].toInt() and 255)
  }
}
private class Pocket(val x: Float, val y: Float, val ax: Float, val ay: Float, val minQ: Float)
private class B(val cx: Float, val cy: Float, val sc: Float)

object Analyzer {
  const val S = 4
  private fun seg(x: Float, y: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val dx = bx - ax; val dy = by - ay; val l = dx * dx + dy * dy
    val t = if (l == 0f) 0f else (((x - ax) * dx + (y - ay) * dy) / l).coerceIn(0f, 1f)
    return hypot(x - (ax + t * dx), y - (ay + t * dy))
  }

  // مكوّنات متصلة (4 اتجاهات) من الخلايا الصحيحة في mask
  private fun comps(m: BooleanArray, gw: Int, gh: Int, x0: Int, y0: Int, x1: Int, y1: Int): List<IntArray> {
    val seen = BooleanArray(m.size); val st = IntArray(m.size); val buf = IntArray(m.size)
    val out = ArrayList<IntArray>()
    for (sy in y0..y1) for (sx in x0..x1) {
      val si = sy * gw + sx
      if (!m[si] || seen[si]) continue
      var sp = 0; st[sp++] = si; seen[si] = true; var cnt = 0
      while (sp > 0) {
        val i = st[--sp]; val x = i % gw; val y = i / gw
        buf[cnt++] = i
        if (x + 1 <= x1) { val ni = i + 1; if (m[ni] && !seen[ni]) { seen[ni] = true; st[sp++] = ni } }
        if (x - 1 >= x0) { val ni = i - 1; if (m[ni] && !seen[ni]) { seen[ni] = true; st[sp++] = ni } }
        if (y + 1 <= y1) { val ni = i + gw; if (m[ni] && !seen[ni]) { seen[ni] = true; st[sp++] = ni } }
        if (y - 1 >= y0) { val ni = i - gw; if (m[ni] && !seen[ni]) { seen[ni] = true; st[sp++] = ni } }
      }
      out.add(buf.copyOf(cnt))
    }
    return out
  }

  // pix = شبكة بكسلات مصغّرة (كل S بكسل)، حجمها gw × gh
  const val T_UNKNOWN = 0; const val T_SOLID = 1; const val T_STRIPE = 2; const val T_EIGHT = 3; const val T_CUE = 4

  fun analyze(pix: IntArray, gw: Int, gh: Int, ex: Rect? = null, cal: Calib? = null, group: Int = 0,
              full: Full? = null, hint: Pair<Float, Float>? = null, det: List<Det>? = null): Analysis {
    val n = gw * gh
    // 1) لون الطاولة: اللون السائد في وسط الشاشة (لأن الخلفية قد تكون الأكثر انتشاراً)
    val hv = FloatArray(3)
    val H = FloatArray(n); val Sa = FloatArray(n); val V = FloatArray(n)
    for (i in 0 until n) { Color.colorToHSV(pix[i], hv); H[i] = hv[0]; Sa[i] = hv[1]; V[i] = hv[2] }
    val cy0 = (gh * 0.3f).toInt(); val cy1 = (gh * 0.7f).toInt(); val cx0 = (gw * 0.3f).toInt(); val cx1 = (gw * 0.7f).toInt()
    val hist = IntArray(36); var tot = 0
    for (y in cy0 until cy1) for (x in cx0 until cx1) {
      val i = y * gw + x
      if (Sa[i] > 0.3f && V[i] > 0.3f) { hist[(H[i] / 10f).toInt().coerceIn(0, 35)]++; tot++ }
    }
    if (tot < 50) return Analysis(emptyList(), "لا أرى طاولة — افتح اللعبة")
    var pkb = 0
    for (b in 1 until 36) if (hist[b] > hist[pkb]) pkb = b
    val center = pkb * 10f + 5f
    var so = 0.0; var ss = 0.0; var vs = 0.0; var nn = 0
    for (y in cy0 until cy1) for (x in cx0 until cx1) {
      val i = y * gw + x
      if (Sa[i] > 0.3f && V[i] > 0.3f) {
        var o = H[i] - center
        while (o > 180f) o -= 360f
        while (o < -180f) o += 360f
        if (abs(o) < 20f) { so += o; ss += Sa[i]; vs += V[i]; nn++ }
      }
    }
    if (nn == 0) return Analysis(emptyList(), "لا أرى طاولة — افتح اللعبة")
    val ref = center + (so / nn).toFloat(); val sref = (ss / nn).toFloat(); val vref = (vs / nn).toFloat()
    // نموذج محلي للون الطاولة: يتحمّل التدرج في الإضاءة، ويفرّق كرات بلون قريب من القماش (أزرق على أزرق)
    val gw1 = gw + 1
    val iC = DoubleArray(gw1 * (gh + 1)); val iH = DoubleArray(gw1 * (gh + 1))
    val iS = DoubleArray(gw1 * (gh + 1)); val iV = DoubleArray(gw1 * (gh + 1))
    val ho = FloatArray(n); val loose = BooleanArray(n)
    for (y in 0 until gh) for (x in 0 until gw) {
      val i = y * gw + x
      var o = H[i] - ref
      while (o > 180f) o -= 360f
      while (o < -180f) o += 360f
      ho[i] = o
      val l = abs(o) < 20f && Sa[i] > 0.35f * sref && V[i] > 0.5f * vref
      loose[i] = l
      val a = (y + 1) * gw1 + x + 1; val b = y * gw1 + x + 1; val cc2 = (y + 1) * gw1 + x; val d0 = y * gw1 + x
      iC[a] = (if (l) 1.0 else 0.0) + iC[b] + iC[cc2] - iC[d0]
      iH[a] = (if (l) o.toDouble() else 0.0) + iH[b] + iH[cc2] - iH[d0]
      iS[a] = (if (l) Sa[i].toDouble() else 0.0) + iS[b] + iS[cc2] - iS[d0]
      iV[a] = (if (l) V[i].toDouble() else 0.0) + iV[b] + iV[cc2] - iV[d0]
    }
    fun box(I: DoubleArray, xa: Int, ya: Int, xb: Int, yb: Int) = I[yb * gw1 + xb] - I[ya * gw1 + xb] - I[yb * gw1 + xa] + I[ya * gw1 + xa]
    val wr = 10
    val felt = BooleanArray(n)
    for (y in 0 until gh) for (x in 0 until gw) {
      val i = y * gw + x
      if (!loose[i]) continue
      val xa = max(0, x - wr); val xb = min(gw, x + wr + 1); val ya = max(0, y - wr); val yb = min(gh, y + wr + 1)
      val cnt = box(iC, xa, ya, xb, yb)
      if (cnt < 0.15 * (xb - xa) * (yb - ya)) continue
      val hm = (box(iH, xa, ya, xb, yb) / cnt).toFloat()
      val sm = (box(iS, xa, ya, xb, yb) / cnt).toFloat()
      val vm = (box(iV, xa, ya, xb, yb) / cnt).toFloat()
      felt[i] = abs(ho[i] - hm) < 7f && abs(Sa[i] - sm) < 0.25f && abs(V[i] - vm) < 0.2f
    }
    // تجاهل مكان الزر العائم حتى لا يُحسب ككرة
    if (ex != null) for (y in max(0, ex.top) until min(gh, ex.bottom)) for (x in max(0, ex.left) until min(gw, ex.right)) felt[y * gw + x] = true
    // 2) حدود الطاولة
    val rc = IntArray(gh); val cc = IntArray(gw)
    for (y in 0 until gh) for (x in 0 until gw) if (felt[y * gw + x]) { rc[y]++; cc[x]++ }
    val rm = rc.max(); val cm = cc.max()
    val ay0 = rc.indexOfFirst { it > rm * 0.5 }; val ay1 = rc.indexOfLast { it > rm * 0.5 }
    val ax0 = cc.indexOfFirst { it > cm * 0.5 }; val ax1 = cc.indexOfLast { it > cm * 0.5 }
    // المعايرة (إن وُجدت) تتفوق على التخمين التلقائي
    val y0 = if (cal != null) (cal.t / S).toInt().coerceIn(1, gh - 2) else ay0
    val y1 = if (cal != null) (cal.b / S).toInt().coerceIn(1, gh - 2) else ay1
    val x0 = if (cal != null) (cal.l / S).toInt().coerceIn(1, gw - 2) else ax0
    val x1 = if (cal != null) (cal.r / S).toInt().coerceIn(1, gw - 2) else ax1
    if (x0 < 0 || y0 < 0 || x1 - x0 < 20 || y1 - y0 < 10) return Analysis(emptyList(), "لم أجد الطاولة — افتح اللعبة")
    val xm = (x0 + x1) / 2f
    val sq = 0.7071f
    // ترتيب الجيوب: علوي أيسر، علوي أوسط، علوي أيمن، سفلي أيسر، سفلي أوسط، سفلي أيمن (المحور = اتجاه الخروج من الجيب)
    val axes = arrayOf(floatArrayOf(-sq, -sq), floatArrayOf(0f, -1f), floatArrayOf(sq, -sq),
      floatArrayOf(-sq, sq), floatArrayOf(0f, 1f), floatArrayOf(sq, sq))
    val pockets = ArrayList<Pocket>()
    for (k in 0 until 6) {
      val px: Float; val py: Float
      if (cal != null) { px = cal.pk[2 * k]; py = cal.pk[2 * k + 1] }
      else {
        px = (when (k % 3) { 0 -> x0.toFloat(); 1 -> xm; else -> x1.toFloat() }) * S
        py = (if (k < 3) y0.toFloat() else y1.toFloat()) * S
      }
      pockets.add(Pocket(px, py, axes[k][0], axes[k][1], if (k % 3 == 1) 0.7f else 0.8f))
    }
    val pk = pockets.map { it.x / S to it.y / S }
    val tw = (x1 - x0).toFloat()
    fun near(x: Float, y: Float) = pk.any { hypot(x - it.first, y - it.second) < 0.035f * tw }
    // 3) كل ما ليس لون الطاولة داخل الحدود
    val mask = BooleanArray(n)
    for (y in y0..y1) for (x in x0..x1) mask[y * gw + x] = !felt[y * gw + x]
    // 4) حجم الكرة = وسيط البقع المستديرة، وإلا نسبة من عرض الطاولة
    val ds = ArrayList<Float>()
    for (c in comps(mask, gw, gh, x0, y0, x1, y1)) {
      if (c.size < 6) continue
      var mnx = Int.MAX_VALUE; var mxx = -1; var mny = Int.MAX_VALUE; var mxy = -1; var sx = 0L; var sy = 0L
      for (i in c) { val x = i % gw; val y = i / gw; sx += x; sy += y
        if (x < mnx) mnx = x; if (x > mxx) mxx = x; if (y < mny) mny = y; if (y > mxy) mxy = y }
      val bw = mxx - mnx + 1; val bh = mxy - mny + 1
      val round = max(bw, bh) <= 1.3f * min(bw, bh) && c.size >= 0.6f * bw * bh
      if (round && !near(sx.toFloat() / c.size, sy.toFloat() / c.size)) ds.add((bw + bh) / 2f)
    }
    ds.sort()
    val d = (if (ds.isEmpty()) 0.03f * tw else ds[ds.size / 2]).coerceIn(0.02f * tw, 0.045f * tw)
    // 5) تآكل (erosion) يزيل الخطوط الرفيعة (عصا التصويب وخط اللعبة) ويترك الكرات
    val re = max(1, (d * 0.33f).roundToInt())
    val offs = ArrayList<Int>()
    for (dy in -re..re) for (dx in -re..re) if (dx * dx + dy * dy <= re * re) offs.add(dy * gw + dx)
    val er = BooleanArray(n)
    for (y in y0 + re..y1 - re) for (x in x0 + re..x1 - re) {
      val i = y * gw + x
      if (!mask[i]) continue
      var ok = true
      for (o in offs) if (!mask[i + o]) { ok = false; break }
      er[i] = ok
    }
    val exp = (Math.PI * max(0.5f, d / 2 - re) * max(0.5f, d / 2 - re)).toFloat()
    val rr = max(2, (d / 2).toInt())
    val found = ArrayList<B>()
    for (c in comps(er, gw, gh, x0, y0, x1, y1)) {
      if (c.size < max(2f, 0.3f * exp) || c.size > 4 * exp + 10) continue
      var sx = 0L; var sy = 0L
      var mnx = Int.MAX_VALUE; var mxx = -1; var mny = Int.MAX_VALUE; var mxy = -1
      for (i in c) { val x = i % gw; val y = i / gw; sx += x; sy += y
        if (x < mnx) mnx = x; if (x > mxx) mxx = x; if (y < mny) mny = y; if (y > mxy) mxy = y }
      val bx = sx.toFloat() / c.size; val by = sy.toFloat() / c.size
      if (near(bx, by)) continue
      val ew = mxx - mnx + 1; val eh = mxy - mny + 1
      if (max(ew, eh) > 2.2f * min(ew, eh) || c.size < 0.4f * ew * eh) continue   // ليست دائرية
      val cX = bx.roundToInt(); val cY = by.roundToInt()
      // الكرة قرص مصمت ومعزول: داخلها غير طاولة وحولها طاولة (يستبعد الحروف والنصوص)
      val r2 = max(2, (d / 2 * 0.85f).toInt()); var inN = 0; var inT = 0
      for (dy in -r2..r2) for (dx in -r2..r2) if (dx * dx + dy * dy <= r2 * r2) {
        if (mask[(cY + dy).coerceIn(0, gh - 1) * gw + (cX + dx).coerceIn(0, gw - 1)]) inN++; inT++ }
      if (inN < 0.85f * inT) continue
      val ri = d / 2 + 1; val ro = d / 2 + 3; val q = ro.toInt() + 1; var ringN = 0; var ringT = 0
      for (dy in -q..q) for (dx in -q..q) { val dd = (dx * dx + dy * dy).toFloat()
        if (dd >= ri * ri && dd <= ro * ro) {
          if (mask[(cY + dy).coerceIn(0, gh - 1) * gw + (cX + dx).coerceIn(0, gw - 1)]) ringN++; ringT++ } }
      if (ringN > 0.5f * ringT) continue
      // بياض الكرة: الكرة البيضاء بيضاء بالكامل بلا ألوان
      val bX = cX; val bY = cY
      var white = 0; var col = 0; var tt = 0
      for (dy in -rr..rr) for (dx in -rr..rr) {
        if (dx * dx + dy * dy > rr * rr) continue
        val x = (bX + dx).coerceIn(0, gw - 1); val y = (bY + dy).coerceIn(0, gh - 1)
        val c0 = pix[y * gw + x]
        val mx = max(Color.red(c0), max(Color.green(c0), Color.blue(c0)))
        val mn = min(Color.red(c0), min(Color.green(c0), Color.blue(c0)))
        if (mn > 170 && mx - mn < 45) white++
        if (mx - mn > 70) col++
        tt++
      }
      found.add(B(bx, by, (white - 1.5f * col) / max(1, tt)))
    }

    // ===== من هنا كل شيء ببكسلات الشاشة الحقيقية =====
    val bL = if (cal != null) cal.l else (x0 * S).toFloat()
    val bT = if (cal != null) cal.t else (y0 * S).toFloat()
    val bR = if (cal != null) cal.r else (x1 * S).toFloat()
    val bB = if (cal != null) cal.b else (y1 * S).toFloat()
    var r0 = d * S / 2f
    val balls = ArrayList<Ball>()
    // نموذج الذكاء الصناعي: يعطي مواقع الكرات وأنواعها مباشرة. إن فشل نرجع للطريقة القديمة (ألوان)
    var useModel = false
    if (det != null) {
      val nearR = 0.035f * (bR - bL)
      val kept = det.filter { dt -> dt.x in bL..bR && dt.y in bT..bB && pockets.none { p -> hypot(dt.x - p.x, dt.y - p.y) < nearR } }
      val cueD = kept.filter { it.cls == 0 }.maxByOrNull { it.conf }
      for (dt in kept) {
        if (dt.cls == 0 && dt !== cueD) continue
        val t = when (dt.cls) { 0 -> T_CUE; 1 -> T_SOLID; 2 -> T_STRIPE; else -> T_EIGHT }
        balls.add(Ball(dt.x, dt.y, dt.r, t, if (t == T_CUE) dt.conf else 0f))
      }
      if (balls.size >= 2 && cueD != null) {
        useModel = true
        val rs = balls.map { it.r }.sorted(); r0 = rs[rs.size / 2]
      } else balls.clear()
    }
    if (!useModel) {
      if (found.size < 2) return Analysis(emptyList(), "لم أجد كرات كافية")
      for (b in found) balls.add(Ball(b.cx * S + S / 2f, b.cy * S + S / 2f, r0, T_UNKNOWN, b.sc))
    }
    var r = r0
    if (full != null) {
      // 1) تحسين مركز الكرة وقطرها بدقة أقل من بكسل (ملاءمة دائرة على حافة الكرة)
      val rad = ArrayList<Float>()
      for (b in balls) {
        val f = refine(full, b.x, b.y, r0, bL, bT, bR, bB)
        if (f != null) { b.x = f[0]; b.y = f[1]; rad.add(f[2]) }
      }
      if (rad.size >= 3) { rad.sort(); r = rad[rad.size / 2].coerceIn(0.85f * r0, 1.2f * r0) }
      // 2) تصنيف الكرات (مصمتة/مخططة/سوداء/بيضاء)
      for (b in balls) { b.r = r; if (!useModel) classify(full, b) }
    }
    var cue = balls.maxByOrNull { it.sc }!!
    if (hint != null && !useModel) {
      val hb = balls.minByOrNull { hypot(it.x - hint.first, it.y - hint.second) }
      if (hb != null && hypot(hb.x - hint.first, hb.y - hint.second) < r) cue = hb
    }
    if (cue.sc < 0.25f) return Analysis(emptyList(), "لم أجد الكرة البيضاء")
    cue.type = T_CUE
    val pts = FloatArray(balls.size * 2)
    for ((k, b) in balls.withIndex()) { pts[2 * k] = b.x; pts[2 * k + 1] = b.y }
    val cx = cue.x; val cy = cue.y
    // 3) قراءة خط التصويب الذي ترسمه اللعبة
    val aim = if (full != null) readAim(full, cx, cy, r, bL, bT, bR, bB) else Float.NaN

    // 4) الكرات المستهدفة حسب مجموعتك
    val others = balls.filter { it !== cue }
    val mine = when (group) {
      1 -> others.filter { it.type == T_SOLID }
      2 -> others.filter { it.type == T_STRIPE }
      else -> others.filter { it.type != T_EIGHT }
    }
    val eight = others.filter { it.type == T_EIGHT }
    val targets = if (mine.isNotEmpty()) mine else if (group != 0 && eight.isNotEmpty()) eight else others

    // 5) البحث عن الضربات (مباشرة + ارتداد من جدار)
    val W = bR - bL
    val lx = bL + r; val hx = bR - r; val ly = bT + r; val hy = bB - r
    val out = ArrayList<Pair<Float, Shot>>()
    for (t in targets) {
      val tx = t.x; val ty = t.y
      for (p in pockets) {
        val ppx = p.x; val ppy = p.y
        for (wl in 0..4) { // 0 مباشر، 1..4 ارتداد
          var ax = ppx; var ay = ppy
          if (wl == 1) ax = 2 * lx - ppx
          if (wl == 2) ax = 2 * hx - ppx
          if (wl == 3) ay = 2 * ly - ppy
          if (wl == 4) ay = 2 * hy - ppy
          val dl = hypot(ax - tx, ay - ty); if (dl < 1f) continue
          val ux = (ax - tx) / dl; val uy = (ay - ty) / dl
          var bx = Float.NaN; var by = Float.NaN
          if (wl > 0) {
            val k = when (wl) { 1 -> (lx - tx) / (ax - tx); 2 -> (hx - tx) / (ax - tx); 3 -> (ly - ty) / (ay - ty); else -> (hy - ty) / (ay - ty) }
            if (k.isNaN() || k <= 0.02f || k >= 0.98f) continue
            bx = tx + (ax - tx) * k; by = ty + (ay - ty) * k
          }
          // زاوية دخول الكرة إلى الجيب (لا تصطدم بحافة الجيب)
          val ex1 = if (wl == 0) ppx - tx else ppx - bx
          val ey1 = if (wl == 0) ppy - ty else ppy - by
          val el = hypot(ex1, ey1); if (el < 1f) continue
          val q = (ex1 / el) * p.ax + (ey1 / el) * p.ay
          if (q < p.minQ) continue
          val gx = tx - ux * 2 * r; val gy = ty - uy * 2 * r
          if (gx < lx || gx > hx || gy < ly || gy > hy) continue
          val vl = hypot(gx - cx, gy - cy); if (vl < 1f) continue
          val cos = ((gx - cx) * ux + (gy - cy) * uy) / vl
          if (cos < 0.5f) continue
          var ok = true
          for (o in balls) {
            if (o === cue || o === t) continue
            val hit = seg(o.x, o.y, cx, cy, gx, gy) < 2.0f * r ||
              (if (wl == 0) seg(o.x, o.y, tx, ty, ppx, ppy) < 2.0f * r
               else seg(o.x, o.y, tx, ty, bx, by) < 2.0f * r || seg(o.x, o.y, bx, by, ppx, ppy) < 2.0f * r)
            if (hit) { ok = false; break }
          }
          if (!ok) continue
          val sc = cos * 2 - (vl + dl) / W - (if (wl > 0) 0.6f else 0f) + 0.5f * q
          val pw = (30 + 70 * (vl + dl) / (1.5f * W) + (if (wl > 0) 10 else 0)).toInt().coerceIn(20, 100)
          out.add(sc to Shot(cx, cy, gx, gy, tx, ty, ppx, ppy, r,
            Math.toDegrees(acos(cos.toDouble().coerceIn(-1.0, 1.0))).toFloat(), pw, bx, by))
        }
      }
    }
    val res = out.sortedByDescending { it.first }.take(5).map { it.second }
    return Analysis(res, if (res.isEmpty()) "لا توجد ضربة واضحة" else "", pts, r, balls, aim)
  }

  // ---------- ملاءمة دائرة (Kåsa) ----------
  private fun fitCircle(xs: FloatArray, ys: FloatArray, n: Int): FloatArray? {
    if (n < 6) return null
    var mx = 0.0; var my = 0.0
    for (i in 0 until n) { mx += xs[i]; my += ys[i] }
    mx /= n; my /= n
    var sxx = 0.0; var sxy = 0.0; var syy = 0.0; var sxz = 0.0; var syz = 0.0; var sz = 0.0
    for (i in 0 until n) {
      val x = xs[i] - mx; val y = ys[i] - my; val z = x * x + y * y
      sxx += x * x; sxy += x * y; syy += y * y; sxz += x * z; syz += y * z; sz += z
    }
    val det = sxx * syy - sxy * sxy
    if (abs(det) < 1e-9) return null
    val dd = (-sxz * syy + syz * sxy) / det
    val ee = (sxy * sxz - sxx * syz) / det
    val ff = -sz / n
    val ccx = -dd / 2; val ccy = -ee / 2
    val rr2 = ccx * ccx + ccy * ccy - ff
    if (rr2 <= 0.0) return null
    return floatArrayOf((ccx + mx).toFloat(), (ccy + my).toFloat(), sqrt(rr2).toFloat())
  }

  // تحسين مركز الكرة: نمشي من الخارج للداخل على 36 شعاعاً حتى نصل لأول لون مختلف عن القماش،
  // ثم نلائم دائرة على نقاط الحافة ونستبعد الشواذ (عصا، خط، كرة مجاورة)
  private fun refine(f: Full, x0: Float, y0: Float, r0: Float, bL: Float, bT: Float, bR: Float, bB: Float): FloatArray? {
    fun inside(x: Float, y: Float) = x >= bL && x <= bR && y >= bT && y <= bB
    val cr = ArrayList<Int>(); val cg = ArrayList<Int>(); val cb = ArrayList<Int>()
    for (k in 0 until 24) {
      val a = k * (2 * PI / 24); val ca = cos(a).toFloat(); val sa = sin(a).toFloat()
      for (m in floatArrayOf(1.7f, 1.95f)) {
        val x = x0 + ca * m * r0; val y = y0 + sa * m * r0
        if (!inside(x, y)) continue
        val c = f.px(x.roundToInt(), y.roundToInt())
        cr.add((c shr 16) and 255); cg.add((c shr 8) and 255); cb.add(c and 255)
      }
    }
    if (cr.size < 14) return null
    cr.sort(); cg.sort(); cb.sort()
    val fr = cr[cr.size / 2]; val fg = cg[cg.size / 2]; val fb = cb[cb.size / 2]
    val exs = FloatArray(36); val eys = FloatArray(36); var n = 0
    for (k in 0 until 36) {
      val a = k * (2 * PI / 36); val ca = cos(a).toFloat(); val sa = sin(a).toFloat()
      var p = 1.5f * r0; var run = 0; var edge = -1f
      while (p >= 0.55f * r0) {
        val x = x0 + ca * p; val y = y0 + sa * p
        if (inside(x, y)) {
          val c = f.px(x.roundToInt(), y.roundToInt())
          val dr = ((c shr 16) and 255) - fr; val dg = ((c shr 8) and 255) - fg; val db = (c and 255) - fb
          if (dr * dr + dg * dg + db * db > 2500) { run++; if (run >= 2) { edge = p + 0.75f; break } } else run = 0
        } else run = 0
        p -= 0.5f
      }
      if (edge > 0f && edge >= 0.7f * r0 && edge <= 1.3f * r0) { exs[n] = x0 + ca * edge; eys[n] = y0 + sa * edge; n++ }
    }
    if (n < 10) return null
    var fit = fitCircle(exs, eys, n) ?: return null
    val resid = FloatArray(n) { abs(hypot(exs[it] - fit[0], eys[it] - fit[1]) - fit[2]) }
    val order = (0 until n).sortedBy { resid[it] }
    val keep = max(8, (n * 0.7f).toInt())
    val tx = FloatArray(keep) { exs[order[it]] }; val ty = FloatArray(keep) { eys[order[it]] }
    fit = fitCircle(tx, ty, keep) ?: return null
    if (fit[2] < 0.8f * r0 || fit[2] > 1.25f * r0 || hypot(fit[0] - x0, fit[1] - y0) > 0.6f * r0) return null
    return fit
  }

  // تصنيف الكرة من ألوان قرصها: بياض/ظلمة/لون، وبياض الحافة الخارجية (المخططة بيضاء عند الأطراف)
  private fun classify(f: Full, b: Ball) {
    val rad = 0.85f * b.r; val ri = rad.toInt() + 1
    var n = 0; var nw = 0; var nd = 0; var nc = 0; var no = 0; var nwo = 0
    for (dy in -ri..ri) for (dx in -ri..ri) {
      val dd = hypot(dx.toFloat(), dy.toFloat()); if (dd > rad) continue
      val c = f.px((b.x + dx).roundToInt(), (b.y + dy).roundToInt())
      val cr = (c shr 16) and 255; val cg = (c shr 8) and 255; val cb = c and 255
      val mx = max(cr, max(cg, cb)); val mn = min(cr, min(cg, cb))
      val white = mn > 165 && mx - mn < 50
      n++
      if (white) nw++ else if (mx < 75) nd++ else if (mx - mn > 55) nc++
      if (dd > 0.55f * b.r) { no++; if (white) nwo++ }
    }
    if (n == 0) return
    val wf = nw.toFloat() / n; val df = nd.toFloat() / n; val cf = nc.toFloat() / n
    val wo = if (no > 0) nwo.toFloat() / no else 0f
    b.sc = wf - 1.5f * cf
    b.type = when {
      df > 0.4f -> T_EIGHT
      cf < 0.2f && wf < 0.3f -> T_UNKNOWN
      wo > 0.18f -> T_STRIPE
      else -> T_SOLID
    }
  }

  // ---------- قراءة خط التصويب ----------
  private fun bright(f: Full, x: Float, y: Float): Boolean {
    val c = f.px(x.roundToInt(), y.roundToInt())
    val cr = (c shr 16) and 255; val cg = (c shr 8) and 255; val cb = c and 255
    return min(cr, min(cg, cb)) > 150 && max(cr, max(cg, cb)) - min(cr, min(cg, cb)) < 80
  }

  // طول الخط الأبيض الرفيع الخارج من الكرة البيضاء بزاوية معيّنة (0 إن لم يوجد)
  private fun aimRun(f: Full, cx: Float, cy: Float, r: Float, ang: Double, bL: Float, bT: Float, bR: Float, bB: Float): Float {
    val dx = cos(ang).toFloat(); val dy = sin(ang).toFloat(); val nx = -dy; val ny = dx
    var d = 1.3f * r; var first = -1f; var last = -1f; var gap = 0
    val maxD = 16f * r
    while (d < maxD) {
      val x = cx + dx * d; val y = cy + dy * d
      if (x < bL || x > bR || y < bT || y > bB) break
      // رفيع: لا يوجد سطوع على جانبيه (يستبعد العصا العريضة والكرات البيضاء)
      val ok = bright(f, x, y) && !bright(f, x + nx * 0.45f * r, y + ny * 0.45f * r) && !bright(f, x - nx * 0.45f * r, y - ny * 0.45f * r)
      if (ok) { if (first < 0f) first = d; last = d; gap = 0 }
      else { gap++; if (first < 0f && d > 2.6f * r) return 0f; if (gap > 4) break }
      d += 1.5f
    }
    return if (first < 0f || first > 2.6f * r) 0f else last - first
  }

  private fun readAim(f: Full, cx: Float, cy: Float, r: Float, bL: Float, bT: Float, bR: Float, bB: Float): Float {
    var best = 0f; var bestA = 0.0
    val n = 720
    for (i in 0 until n) {
      val a = i * 2 * PI / n
      val l = aimRun(f, cx, cy, r, a, bL, bT, bR, bB)
      if (l > best) { best = l; bestA = a }
    }
    if (best < 4f * r) return Float.NaN
    val la = ArrayList<Double>(); val ll = ArrayList<Float>(); var mxl = 0f
    for (k in -40..40) {
      val a = bestA + k * 0.05 * PI / 180
      val l = aimRun(f, cx, cy, r, a, bL, bT, bR, bB)
      la.add(a); ll.add(l); if (l > mxl) mxl = l
    }
    var sa = 0.0; var cnt = 0
    for (i in la.indices) if (ll[i] >= 0.97f * mxl) { sa += la[i]; cnt++ }
    return if (cnt == 0) bestA.toFloat() else (sa / cnt).toFloat()
  }
}
