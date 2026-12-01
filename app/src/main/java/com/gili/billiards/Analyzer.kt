package com.gili.billiards
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.*

class Shot(val cx: Float, val cy: Float, val gx: Float, val gy: Float, val tx: Float, val ty: Float,
           val px: Float, val py: Float, val r: Float, val cut: Float, var power: Int, val bx: Float, val by: Float) {
  var after: FloatArray = FloatArray(0)   // اتجاه الكرة البيضاء بعد الاصطدام (بلا دوران)
  var scratch = false                      // هل يدخل مسار البيضاء بعد الاصطدام جيباً
  var key = -1                             // مفتاح ثابت (هدف+جيب+جدار) لإبقاء الاختيار بعد كل تحديث
  var pocketIdx = -1
  var wall = 0                             // 0 مباشر، 1 يسار، 2 يمين، 3 أعلى، 4 أسفل (جدار الارتداد)
  var throwAdj = 0.0                       // تعويض انحراف الاصطدام (راديان، موجب = مع عقارب الساعة على الشاشة) إن لزم؛ 0 = لا حاجة
}
// كرة على الشاشة (بكسلات حقيقية): النوع 0 مجهول، 1 مصمتة، 2 مخططة، 3 سوداء (8)، 4 بيضاء، 5 ليست كرة (تجاهل)
class Ball(var x: Float, var y: Float, var r: Float, var type: Int, var sc: Float)
// تصحيح يدوي من المستخدم: نوع كرة عند موضع معيّن، أو كرة أضافها يدوياً (added)
class Ov(val x: Float, val y: Float, val type: Int, val added: Boolean)
// تتبّع خط التصويب الذي قرأناه من اللعبة: المسار مع الارتدادات، الكرة الشبحية، مسار الكرة الهدف، واتجاه البيضاء بعد الاصطدام
class AimRes(val path: FloatArray, val bounces: FloatArray, val gx: Float, val gy: Float, val r: Float,
             val obj: FloatArray, val cue: FloatArray, val scratch: Boolean, val objPocket: Boolean)
// نتيجة قراءة الصورة فقط (بلا تخطيط ضربات): الكرات، البيضاء، زاوية خط اللعبة، الجيوب. التخطيط في Planner
// aim = زاوية خط التصويب الذي تعرضه اللعبة (راديان) أو NaN إن لم يُوجد
class Analysis(val msg: String, val pts: FloatArray = FloatArray(0), val r: Float = 0f,
               val balls: List<Ball> = emptyList(), val cue: Ball? = null, val aim: Float = Float.NaN,
               val unknown: Int = 0, val calUsed: Calib? = null, val pk: List<Pk> = emptyList(),
               val eSample: Float = Float.NaN, val eAxis: Int = -1)   // eAxis: 1 = جدار عمودي (x)، 0 = أفقي (y)، -1 = لا عيّنة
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

  // مصفوفات عمل يُعاد استخدامها بين التحليلات (كل خيط له نسخته) بدل تخصيص ~5MB جديدة كل مرة.
  // كلها تُصفَّر قبل الاستخدام وبالحجم المطلوب تماماً، ولا يتسرّب أي منها إلى نتيجة Analysis.
  private class Scratch {
    val f = arrayOfNulls<FloatArray>(4); val d = arrayOfNulls<DoubleArray>(4)
    val b = arrayOfNulls<BooleanArray>(5); val i = arrayOfNulls<IntArray>(2)
  }
  private val scratch = ThreadLocal.withInitial { Scratch() }
  private fun fl(k: Int, n: Int): FloatArray { val sc = scratch.get()!!; var a = sc.f[k]; if (a == null || a.size != n) { a = FloatArray(n); sc.f[k] = a } else a.fill(0f); return a }
  private fun db(k: Int, n: Int): DoubleArray { val sc = scratch.get()!!; var a = sc.d[k]; if (a == null || a.size != n) { a = DoubleArray(n); sc.d[k] = a } else a.fill(0.0); return a }
  private fun bl(k: Int, n: Int): BooleanArray { val sc = scratch.get()!!; var a = sc.b[k]; if (a == null || a.size != n) { a = BooleanArray(n); sc.b[k] = a } else a.fill(false); return a }
  private fun ia(k: Int, n: Int): IntArray { val sc = scratch.get()!!; var a = sc.i[k]; if (a == null || a.size != n) { a = IntArray(n); sc.i[k] = a } else a.fill(0); return a }
  /** تحرير مصفوفات العمل (عند نفاد الذاكرة أو إيقاف الخدمة). */
  fun releaseScratch() { scratch.remove() }
  private fun seg(x: Float, y: Float, ax: Float, ay: Float, bx: Float, by: Float): Float = Geo.seg(x, y, ax, ay, bx, by)

  // مكوّنات متصلة (4 اتجاهات) من الخلايا الصحيحة في mask
  private fun comps(m: BooleanArray, gw: Int, gh: Int, x0: Int, y0: Int, x1: Int, y1: Int): List<IntArray> {
    val seen = bl(4, m.size); val st = ia(0, m.size); val buf = ia(1, m.size)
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
  const val T_UNKNOWN = 0; const val T_SOLID = 1; const val T_STRIPE = 2; const val T_EIGHT = 3; const val T_CUE = 4; const val T_IGN = 5

  fun analyze(pix: IntArray, gw: Int, gh: Int, ex: List<Rect> = emptyList(), calIn: Calib? = null, group: Int = 0,
              full: Full? = null, hint: Pair<Float, Float>? = null, ov: List<Ov> = emptyList(), aimHint: Float = Float.NaN): Analysis {
    val n = gw * gh
    // 1) لون الطاولة: اللون السائد في وسط الشاشة (لأن الخلفية قد تكون الأكثر انتشاراً)
    val hv = FloatArray(3)
    val H = fl(0, n); val Sa = fl(1, n); val V = fl(2, n)
    for (i in 0 until n) { Color.colorToHSV(pix[i], hv); H[i] = hv[0]; Sa[i] = hv[1]; V[i] = hv[2] }
    val cy0 = (gh * 0.3f).toInt(); val cy1 = (gh * 0.7f).toInt(); val cx0 = (gw * 0.3f).toInt(); val cx1 = (gw * 0.7f).toInt()
    val hist = IntArray(36); var tot = 0
    for (y in cy0 until cy1) for (x in cx0 until cx1) {
      val i = y * gw + x
      if (Sa[i] > 0.3f && V[i] > 0.3f) { hist[(H[i] / 10f).toInt().coerceIn(0, 35)]++; tot++ }
    }
    if (tot < 50) return Analysis("لا أرى طاولة — افتح اللعبة")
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
    if (nn == 0) return Analysis("لا أرى طاولة — افتح اللعبة")
    val ref = center + (so / nn).toFloat(); val sref = (ss / nn).toFloat(); val vref = (vs / nn).toFloat()
    // نموذج محلي للون الطاولة: يتحمّل التدرج في الإضاءة، ويفرّق كرات بلون قريب من القماش (أزرق على أزرق)
    val gw1 = gw + 1
    val iC = db(0, gw1 * (gh + 1)); val iH = db(1, gw1 * (gh + 1))
    val iS = db(2, gw1 * (gh + 1)); val iV = db(3, gw1 * (gh + 1))
    val ho = fl(3, n); val loose = bl(0, n)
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
    val felt = bl(1, n)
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
    for (e in ex) for (y in max(0, e.top) until min(gh, e.bottom)) for (x in max(0, e.left) until min(gw, e.right)) felt[y * gw + x] = true
    // 2) حدود الطاولة
    val rc = IntArray(gh); val cc = IntArray(gw)
    for (y in 0 until gh) for (x in 0 until gw) if (felt[y * gw + x]) { rc[y]++; cc[x]++ }
    val rm = rc.max(); val cm = cc.max()
    val ay0 = rc.indexOfFirst { it > rm * 0.5 }; val ay1 = rc.indexOfLast { it > rm * 0.5 }
    val ax0 = cc.indexOfFirst { it > cm * 0.5 }; val ax1 = cc.indexOfLast { it > cm * 0.5 }
    // المعايرة اليدوية (إن وُجدت) تتفوق على التلقائية؛ وإلا نعاير تلقائياً من حواف القماش والجيوب
    val cal: Calib? = calIn ?: (if (full != null) autoCalib(full, felt, gw, gh, ax0, ay0, ax1, ay1) else null)
    if (cal == null) return Analysis("لم أجد الطاولة — افتح اللعبة (أو اضغط 🎯)")
    val y0 = if (cal != null) (cal.t / S).toInt().coerceIn(1, gh - 2) else ay0
    val y1 = if (cal != null) (cal.b / S).toInt().coerceIn(1, gh - 2) else ay1
    val x0 = if (cal != null) (cal.l / S).toInt().coerceIn(1, gw - 2) else ax0
    val x1 = if (cal != null) (cal.r / S).toInt().coerceIn(1, gw - 2) else ax1
    if (x0 < 0 || y0 < 0 || x1 - x0 < 20 || y1 - y0 < 10) return Analysis("لم أجد الطاولة — افتح اللعبة")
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
    val mask = bl(3, n)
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
    val er = bl(2, n)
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
    val bL = cal.l; val bT = cal.t; val bR = cal.r; val bB = cal.b
    val r0 = d * S / 2f
    if (found.size < 2) return Analysis("لم أجد كرات كافية")
    val balls = ArrayList<Ball>()
    for (b in found) balls.add(Ball(b.cx * S + S / 2f, b.cy * S + S / 2f, r0, T_UNKNOWN, b.sc))
    var r = r0
    if (full != null) {
      // 1) تحسين مركز الكرة وقطرها بدقة أقل من بكسل (ملاءمة دائرة على حافة الكرة)
      val rad = ArrayList<Float>()
      for (b in balls) {
        val f = refine(full, b.x, b.y, r0, bL, bT, bR, bB)
        if (f != null) { b.x = f[0]; b.y = f[1]; rad.add(f[2]) }
      }
      if (rad.size >= 3) { rad.sort(); r = rad[rad.size / 2].coerceIn(0.85f * r0, 1.2f * r0) }
      // 2) تصنيف الكرات (مصمتة/مخططة/سوداء/بيضاء) من ألوانها
      for (b in balls) { b.r = r; classify(full, b) }
    }
    // 3) التصحيحات اليدوية (🛠): نوع كرة، أو حذف قراءة خاطئة، أو إضافة كرة لم تُكتشف
    for (o in ov) {
      var nb: Ball? = null; var nd = Float.MAX_VALUE
      for (b in balls) { val dd = hypot(b.x - o.x, b.y - o.y); if (dd < nd) { nd = dd; nb = b } }
      if (nb != null && nd <= 0.9f * r) {
        if (o.type == T_IGN) balls.remove(nb) else { nb.type = o.type; if (o.type == T_CUE) nb.sc = 10f }
      } else if (o.added && o.type != T_IGN) {
        var ax = o.x; var ay = o.y
        if (full != null) { val f = refine(full, o.x, o.y, r, bL, bT, bR, bB); if (f != null) { ax = f[0]; ay = f[1] } }
        if (ax >= bL && ax <= bR && ay >= bT && ay <= bB) balls.add(Ball(ax, ay, r, o.type, if (o.type == T_CUE) 10f else 0f))
      }
    }
    if (balls.size < 2) return Analysis("لم أجد كرات كافية")
    val forced = balls.filter { it.type == T_CUE }.maxByOrNull { it.sc }
    val cue0: Ball? = forced ?: run {
      var c0 = balls.maxByOrNull { it.sc }!!
      if (hint != null) {
        val hb = balls.minByOrNull { hypot(it.x - hint.first, it.y - hint.second) }
        if (hb != null && hypot(hb.x - hint.first, hb.y - hint.second) < r) c0 = hb
      }
      c0
    }
    // البيضاء مخفية (خلف العصا مثلاً): لا نُسقط التحليل؛ نُرجع الكرات بلا بيضاء ويحتفظ المشهد الدائم بآخر موضع لها
    val cue: Ball? = if (cue0 != null && forced == null && cue0.sc < 0.25f) null else cue0
    for (b in balls) if (b !== cue && b.type == T_CUE) b.type = T_UNKNOWN
    if (cue != null) cue.type = T_CUE
    val pts = FloatArray(balls.size * 2)
    for ((k, b) in balls.withIndex()) { pts[2 * k] = b.x; pts[2 * k + 1] = b.y }
    // قراءة خط التصويب الذي ترسمه اللعبة (من البيضاء فقط)
    val aim = if (full != null && cue != null) readAim(full, cue.x, cue.y, r, bL, bT, bR, bB, aimHint) else Float.NaN
    val unk = balls.count { it !== cue && it.type == T_UNKNOWN }
    // تجربة فيزياء: إن ارتدّ خط اللعبة عن جدار قبل أي كرة، نقيس ميل الساق المنعكسة ونستخرج معامل الارتداد
    var eS = Float.NaN; var eAx = -1
    if (full != null && cue != null && !aim.isNaN()) {
      val oth = balls.filter { it !== cue }
      val lx = bL + r; val hx = bR - r; val ly = bT + r; val hy = bB - r
      val ar = Planner.buildAim(aim.toDouble(), cue.x, cue.y, oth, lx, hx, ly, hy, r, pockets.map { it.x to it.y })
      val eb = bounceE(full, ar, r, lx, hx, ly, hy, bL, bT, bR, bB)
      if (eb != null) { eS = eb.first; eAx = eb.second }
    }
    return Analysis(if (cue == null) "لم أجد الكرة البيضاء" else "", pts, r, balls, cue, aim, unk, cal, pockets.map { Pk(it.x, it.y, it.ax, it.ay, it.minQ) }, eS, eAx)
  }

  // ---------- معايرة تلقائية ----------
  // حواف القماش بدقة بكسل: من داخل القماش نمشي للخارج على 16 خطاً حتى أول لون مختلف، ونأخذ الوسيط (يتجاهل الكرات).
  // الجيوب: موضع هندسي مبدئي عند الزوايا ومنتصف الطول، ثم وسيط البكسلات السوداء القريبة منه.
  private fun autoCalib(f: Full, felt: BooleanArray, gw: Int, gh: Int, ax0: Int, ay0: Int, ax1: Int, ay1: Int): Calib? {
    TableCalibrator.verify(f, f.w, f.h)?.let { return it }   // تخطيط اللعبة المعروف: دقيق ومستقر
    if (ax0 < 0 || ay0 < 0 || ax1 - ax0 < 20 || ay1 - ay0 < 10) return null
    val asp = (ax1 - ax0).toFloat() / (ay1 - ay0)
    if (asp < 1.4f || asp > 2.7f) return null
    val xa = ax0 + (ax1 - ax0) * 3 / 10; val xb = ax1 - (ax1 - ax0) * 3 / 10
    val ya = ay0 + (ay1 - ay0) * 3 / 10; val yb = ay1 - (ay1 - ay0) * 3 / 10
    val cr = ArrayList<Int>(); val cg = ArrayList<Int>(); val cb = ArrayList<Int>()
    var gy = ya
    while (gy <= yb) {
      var gx = xa
      while (gx <= xb) {
        if (felt[gy * gw + gx]) {
          val c = f.px(gx * S + S / 2, gy * S + S / 2)
          cr.add((c shr 16) and 255); cg.add((c shr 8) and 255); cb.add(c and 255)
        }
        gx += 2
      }
      gy += 2
    }
    if (cr.size < 30) return null
    cr.sort(); cg.sort(); cb.sort()
    val fr = cr[cr.size / 2]; val fg = cg[cg.size / 2]; val fb = cb[cb.size / 2]
    fun d2(c: Int, rr: Int, gg: Int, bb: Int): Int {
      val dr = ((c shr 16) and 255) - rr; val dg = ((c shr 8) and 255) - gg; val db = (c and 255) - bb
      return dr * dr + dg * dg + db * db
    }
    // horiz = حافة أفقية (علوية/سفلية): u = x والحركة على y؛ وإلا u = y والحركة على x
    fun edge(horiz: Boolean, u: Int, start: Int, step: Int, maxK: Int): Float {
      fun at(p: Int): Int = if (horiz) f.px(u, p) else f.px(p, u)
      val ci = at(start)
      if (d2(ci, fr, fg, fb) > 3000) return Float.NaN   // ليس قماشاً (كرة مثلاً) فنتجاهل هذا الخط
      val ir = (ci shr 16) and 255; val ig = (ci shr 8) and 255; val ib = ci and 255
      var last = start; var run = 0
      for (k in 1..maxK) {
        val p = start + step * k
        if (d2(at(p), ir, ig, ib) > 2500) { run++; if (run >= 2) return last + step * 0.5f }
        else { run = 0; last = p }
      }
      return Float.NaN
    }
    fun med(l: ArrayList<Float>): Float { l.sort(); return l[l.size / 2] }
    val topV = ArrayList<Float>(); val botV = ArrayList<Float>(); val lefV = ArrayList<Float>(); val rigV = ArrayList<Float>()
    val nn = 15
    for (i in 0..nn) {
      val u = xa * S + (xb - xa) * S * i / nn
      val t = edge(true, u, ay0 * S + 2 * S, -1, 6 * S); if (!t.isNaN()) topV.add(t)
      val b = edge(true, u, (ay1 + 1) * S - 1 - 2 * S, 1, 6 * S); if (!b.isNaN()) botV.add(b)
      val v = ya * S + (yb - ya) * S * i / nn
      val l = edge(false, v, ax0 * S + 2 * S, -1, 6 * S); if (!l.isNaN()) lefV.add(l)
      val rr = edge(false, v, (ax1 + 1) * S - 1 - 2 * S, 1, 6 * S); if (!rr.isNaN()) rigV.add(rr)
    }
    val eT = if (topV.size >= 5) med(topV) else (ay0 * S).toFloat()
    val eB = if (botV.size >= 5) med(botV) else ((ay1 + 1) * S).toFloat()
    val eL = if (lefV.size >= 5) med(lefV) else (ax0 * S).toFloat()
    val eR = if (rigV.size >= 5) med(rigV) else ((ax1 + 1) * S).toFloat()
    if (eR - eL < 100f || eB - eT < 50f) return null
    val rE = 0.015f * (eR - eL)   // نصف قطر الكرة التقريبي
    val mx = (eL + eR) / 2f
    val exs = floatArrayOf(eL, mx, eR, eL, mx, eR); val eys = floatArrayOf(eT, eT, eT, eB, eB, eB)
    val dxs = floatArrayOf(-1f, 0f, 1f, -1f, 0f, 1f); val dys = floatArrayOf(-1f, -1f, -1f, 1f, 1f, 1f)
    val pk = FloatArray(12)
    // الزوايا (0,2,3,5): موضع مبدئي ثم وسيط البكسلات السوداء القريبة (دقيقة)
    for (k in intArrayOf(0, 2, 3, 5)) {
      val prior = 0.8f * rE
      var qx = exs[k] + dxs[k] * prior; var qy = eys[k] + dys[k] * prior
      val win = (3.2f * rE).toInt()
      val xs = ArrayList<Int>(); val ys = ArrayList<Int>()
      for (yy in (qy.toInt() - win)..(qy.toInt() + win)) for (xx in (qx.toInt() - win)..(qx.toInt() + win)) {
        if (xx < 0 || yy < 0 || xx >= f.w || yy >= f.h) continue
        // نتجاهل عمق الطاولة حتى لا تُحسب الكرة السوداء
        if (xx > eL + 1.2f * rE && xx < eR - 1.2f * rE && yy > eT + 1.2f * rE && yy < eB - 1.2f * rE) continue
        val c = f.px(xx, yy)
        if (max((c shr 16) and 255, max((c shr 8) and 255, c and 255)) < 45) { xs.add(xx); ys.add(yy) }
      }
      if (xs.size >= 40) {
        xs.sort(); ys.sort()
        val cx2 = xs[xs.size / 2].toFloat(); val cy2 = ys[ys.size / 2].toFloat()
        if (hypot(cx2 - qx, cy2 - qy) <= 2.5f * rE) { qx = cx2; qy = cy2 }
      }
      pk[2 * k] = qx; pk[2 * k + 1] = qy
    }
    // الحدود والجيوب الوسطى تُشتق من الزوايا الأربع بنسب الطاولة الثابتة (الكشف المباشر كان ينحرف للخارج ≈30 بكسل)
    val xL = (pk[0] + pk[6]) / 2f; val xR = (pk[4] + pk[10]) / 2f
    var yT = (pk[1] + pk[5]) / 2f; var yB = (pk[7] + pk[11]) / 2f
    val eyp = (xR - xL) * TableCalibrator.TABLE_AR           // الارتفاع المتوقع من نسبة الأبعاد
    if (abs((yB - yT) - eyp) > 0.02f * (xR - xL)) { val c = (yT + yB) / 2f; yT = c - eyp / 2f; yB = c + eyp / 2f }
    return TableCalibrator.fromCorners(f.w, f.h, xL, xR, yT, yB)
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
    return min(cr, min(cg, cb)) > 120 && max(cr, max(cg, cb)) - min(cr, min(cg, cb)) < 80   // خط الخصم أخفت (≈155) فنخفض العتبة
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

  private fun readAim(f: Full, cx: Float, cy: Float, r: Float, bL: Float, bT: Float, bR: Float, bB: Float, hint: Float = Float.NaN): Float {
    var best = 0f; var bestA = 0.0
    // بحث سريع حول آخر زاوية معروفة (±8° بخطوة 0.1°)، وإن لم نجد خطاً نمسح 720 زاوية كاملة
    if (!hint.isNaN()) {
      val step = 0.1 * PI / 180; val m = 80
      for (k in -m..m) {
        val a = hint + k * step
        val l = aimRun(f, cx, cy, r, a, bL, bT, bR, bB)
        if (l > best) { best = l; bestA = a }
      }
    }
    // نتيجة التلميح تُقبل فقط إن كان الخط شبه كامل (≥ 12 نصف قطر)؛ وإلا نمسح كل الزوايا ونأخذ الأفضل
    if (best < 12f * r) {
      val n = 720
      for (i in 0 until n) {
        val a = i * 2 * PI / n
        val l = aimRun(f, cx, cy, r, a, bL, bT, bR, bB)
        if (l > best) { best = l; bestA = a }
      }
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
    val a0 = if (cnt == 0) bestA else sa / cnt
    return refineAim(f, cx, cy, r, a0, bL, bT, bR, bB).toFloat()
  }

  // ملاءمة خط مستقيم (انحدار) على مراكز بكسلات الخط الأبيض عرضياً → زاوية أدق من المسح بالزوايا
  private fun refineAim(f: Full, cx: Float, cy: Float, r: Float, a0: Double, bL: Float, bT: Float, bR: Float, bB: Float): Double {
    val dx = cos(a0).toFloat(); val dy = sin(a0).toFloat(); val nx = -dy; val ny = dx
    var sd = 0.0; var ss = 0.0; var sdd = 0.0; var sds = 0.0; var n = 0
    var d = 1.6f * r
    while (d < 16f * r) {
      val x = cx + dx * d; val y = cy + dy * d
      if (x < bL || x > bR || y < bT || y > bB) break
      var sw = 0f; var sp = 0f; var s = -0.5f * r
      while (s <= 0.5f * r) { if (bright(f, x + nx * s, y + ny * s)) { sw += 1f; sp += s }; s += 1f }
      if (sw >= 1f && sw <= 7f) { val c = (sp / sw).toDouble(); sd += d; ss += c; sdd += d.toDouble() * d; sds += d * c; n++ }
      d += 3f
    }
    if (n < 12) return a0
    val den = n * sdd - sd * sd
    if (abs(den) < 1e-6) return a0
    val slope = (n * sds - sd * ss) / den
    if (abs(slope) > 0.02) return a0
    return a0 + atan(slope)
  }

  // معامل ارتداد الجدار من خط اللعبة نفسه: نمسح الساق المنعكسة ونقارن ميلها بالساق الواردة (NaN إن لم تصلح العيّنة)
  private fun bounceE(f: Full, ar: AimRes, r: Float, lx: Float, hx: Float, ly: Float, hy: Float,
                      bL: Float, bT: Float, bR: Float, bB: Float): Pair<Float, Int>? {
    if (ar.path.size < 4 || ar.bounces.size < 3) return null
    val px = ar.bounces[0]; val py = ar.bounces[1]
    if (hypot(ar.path[2] - px, ar.path[3] - py) > 1f) return null     // اصطدام بكرة قبل الجدار
    val ux = px - ar.path[0]; val uy = py - ar.path[1]; val ul = hypot(ux, uy)
    if (ul < 3f * r) return null
    val ix = ux / ul; val iy = uy / ul
    val hitX = abs(px - lx) < 1.5f || abs(px - hx) < 1.5f
    val hitY = abs(py - ly) < 1.5f || abs(py - hy) < 1.5f
    if (hitX == hitY) return null                                       // زاوية/غير واضح
    val th = Math.toDegrees(if (hitX) atan2(abs(iy), abs(ix)).toDouble() else atan2(abs(ix), abs(iy)).toDouble())
    if (th < 15.0 || th > 70.0) return null                             // زاوية سقوط مناسبة للقياس
    val e0 = Physics.eFor(hitX)   // نمركز البحث حول المعامل الحالي لهذا المحور
    val ox = if (hitX) -ix * e0 else ix; val oy = if (hitY) -iy * e0 else iy
    val a0 = atan2(oy, ox).toDouble()
    var best = 0f; var bestA = a0
    for (k in -80..80) {
      val a = a0 + k * 0.25 * PI / 180
      val l = aimRun(f, px, py, r, a, bL, bT, bR, bB)
      if (l > best) { best = l; bestA = a }
    }
    if (best < 5f * r) return null
    var sa = 0.0; var cnt = 0
    for (j in -10..10) {
      val a = bestA + j * 0.05 * PI / 180
      if (aimRun(f, px, py, r, a, bL, bT, bR, bB) >= 0.97f * best) { sa += a; cnt++ }
    }
    val m = if (cnt == 0) bestA else sa / cnt
    val mx = cos(m).toFloat(); val my = sin(m).toFloat()
    if (hitX && (mx * ix > 0f || abs(my) < 0.15f)) return null
    if (hitY && (my * iy > 0f || abs(mx) < 0.15f)) return null
    val eM = if (hitX) (abs(mx) / abs(my)) / (abs(ix) / abs(iy)) else (abs(my) / abs(mx)) / (abs(iy) / abs(ix))
    return if (eM.isNaN() || eM.isInfinite()) null else Pair(eM, if (hitX) 1 else 0)
  }
}
