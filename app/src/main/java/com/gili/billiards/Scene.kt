package com.gili.billiards
import kotlin.math.*

// جيب بإحداثيات الشاشة: (x,y) المركز، (ax,ay) اتجاه دخول الكرة، minQ أدنى جيب تمام لزاوية الدخول
class Pk(val x: Float, val y: Float, val ax: Float, val ay: Float, val minQ: Float)

// كرة متتبَّعة بهوية ثابتة بين التحليلات (بدل إعادة بناء المشهد كل مرة)
class Track(val id: Int, var x: Float, var y: Float, var type: Int, var sc: Float) {
  var n = 1             // عدد القراءات المتوسَّطة لموضع ساكن (تنعيم المركز)
  var seen = 1          // عدد مرات الرؤية المتتالية (للتأكد قبل الإضافة)
  var missed = 0        // عدد التحليلات المتتالية التي غابت فيها
  var confirmed = false
}

// مفتاح ثابت للضربة: هدف + جيب + نوع (مباشر/جدار) — يُبقي الاختيار بعد كل تحديث
fun shotKey(tid: Int, pk: Int, wl: Int) = tid * 100 + pk * 10 + wl

// المشهد الدائم: يتحدّث تدريجياً ولا يُمسح إلا بتغيّر الشاشة أو الإيقاف
class Scene {
  val tracks = ArrayList<Track>()
  private var nextId = 1
  var cueId = -1
  var r = 0f
  var cal: Calib? = null
  var pockets: List<Pk> = emptyList()
  var lx = 0f; var hx = 0f; var ly = 0f; var hy = 0f
  var group = 0
  var version = 0               // يزيد عند أي تغيير فعلي في الكرات/الطاولة
  var shots: List<Shot> = emptyList()
  var selKey = -1               // الضربة المحدَّدة (مفتاح ثابت)
  var aimAngle = Float.NaN      // آخر زاوية تصويب مقروءة من اللعبة (راديان)
  var aimAt = 0L
  var aimRes: AimRes? = null
  var aimIsLive = false         // true: من اللعبة الآن، false: محفوظة/مقترحة
  var lastUpdate = 0L
  var status = ""
  var unknown = 0
  var manualTarget = -1         // كرة هدف اخترتها بيدك من نافذة التصويب (-1 = تلقائي حسب المجموعة)
  var routeMode = 0             // نوع مسار الكرة الهدف: 0 تلقائي، 1 مباشر فقط، 2 ارتداد فقط
  var aimPickId = -1            // الكرة التي يشير إليها خط التصويب الحيّ الآن (-1 = لا شيء)
  var aimPickSince = 0L         // منذ متى يثبت التصويب على هذه الكرة
  var aimIgnoreAngle = Float.NaN // بعد لمس كرة يدوياً نتجاهل التصويب القديم حتى يتحرك خط اللعبة فعلاً
  var noShot = ""                // سبب غياب الضربات حين يكون مرتبطاً بنوع المسار المختار (مباشر/ارتداد)
  var frozen = false            // الكرات تتحرك الآن: نُبقي آخر خطوط مستقرة باهتة حتى تسكن
  var moved = 0                 // عدد الكرات التي تحرّكت في آخر دمج (لاكتشاف ضربة حقيقية)

  fun cue(): Track? = tracks.firstOrNull { it.id == cueId }
  fun has() = r > 0f && cue() != null

  fun clearAll() {
    tracks.clear(); cueId = -1; shots = emptyList(); selKey = -1; aimAngle = Float.NaN
    aimRes = null; aimIsLive = false; frozen = false; manualTarget = -1; aimPickId = -1; aimPickSince = 0L; aimIgnoreAngle = Float.NaN; noShot = ""; version++; status = ""; unknown = 0
  }

  // يطابق كرات التحليل الجديد مع المتتبَّعة. يرجع true إن تغيّر شيء فعلاً (كرة تحرّكت/أُضيفت/حُذفت)
  fun merge(det: List<Ball>, cueBall: Ball?, rr: Float, strict: Boolean): Boolean {
    var changed = false
    var movedN = 0
    r = rr
    val tol = 0.45f * rr
    val used = BooleanArray(det.size)
    // 1) أقرب مطابقة لكل كرة قديمة (الأقرب أولاً حتى لا تُسرق المطابقة)
    class Pr(val ti: Int, val di: Int, val d: Float)
    val prs = ArrayList<Pr>()
    for ((ti, t) in tracks.withIndex()) for ((di, b) in det.withIndex()) {
      val d = hypot(t.x - b.x, t.y - b.y)
      if (d <= 3.2f * rr) prs.add(Pr(ti, di, d))
    }
    prs.sortBy { it.d }
    val oldN = tracks.size
    val tDone = BooleanArray(oldN)
    for (p in prs) {
      if (tDone[p.ti] || used[p.di]) continue
      val t = tracks[p.ti]; val b = det[p.di]
      // كرة ساكنة: نقبل قفزة صغيرة فقط كضجيج؛ كرة تحرّكت فعلاً تُحدَّث
      if (p.d > tol) { t.x = b.x; t.y = b.y; changed = true; movedN++; t.n = 1 }
      else { t.n = min(t.n + 1, 8); t.x += (b.x - t.x) / t.n; t.y += (b.y - t.y) / t.n }
      if (b.type != t.type) {
        // لا نبدّل نوعاً مصنَّفاً بنوع مجهول؛ ونبدّل فقط إن تكرر
        if (b.type != Analyzer.T_UNKNOWN || t.type == Analyzer.T_UNKNOWN) { t.type = b.type; changed = true }
      }
      t.sc = b.sc; t.missed = 0; t.seen++
      if (!t.confirmed && t.seen >= (if (strict) 2 else 1)) { t.confirmed = true; changed = true }   // تأكيد كرة جديدة = تغيّر فعلي
      tDone[p.ti] = true; used[p.di] = true
    }
    // 1ب) كرة تحرّكت أبعد من بوابة المطابقة (وضع البيضاء بيدك، أو بعد ضربة): نُبقي هويتها حتى لا يبقى «شبح» في الموضع القديم
    fun jump(ti: Int, di: Int) {
      val t = tracks[ti]; val b = det[di]
      t.x = b.x; t.y = b.y; t.sc = b.sc; t.missed = 0; t.seen++
      if (b.type != Analyzer.T_UNKNOWN) t.type = b.type
      if (!t.confirmed && t.seen >= (if (strict) 2 else 1)) t.confirmed = true
      tDone[ti] = true; used[di] = true; changed = true; movedN++
    }
    if (cueBall != null) {
      val ci = det.indexOf(cueBall)
      val ti = (0 until oldN).firstOrNull { tracks[it].id == cueId }
      if (ci >= 0 && !used[ci] && ti != null && !tDone[ti]) jump(ti, ci)
    }
    for (ty in intArrayOf(Analyzer.T_SOLID, Analyzer.T_STRIPE, Analyzer.T_EIGHT)) {
      val oi = (0 until oldN).filter { !tDone[it] && tracks[it].type == ty }
      val ni = det.indices.filter { !used[it] && det[it].type == ty }
      if (oi.size == 1 && ni.size == 1) jump(oi[0], ni[0])
    }
    // 2) كرات جديدة
    for ((di, b) in det.withIndex()) {
      if (used[di]) continue
      val t = Track(nextId++, b.x, b.y, b.type, b.sc)
      if (!strict) t.confirmed = true
      tracks.add(t); if (t.confirmed) changed = true
    }
    // 3) كرات غابت: نبقيها (قد تكون خلف العصا) حتى تغيب مراراً
    for (i in 0 until oldN) if (!tDone[i]) tracks[i].missed++
    val before = tracks.size
    tracks.removeAll { it.missed >= (if (it.id == cueId) 5 else 3) || (!it.confirmed && it.missed >= 1) }
    if (tracks.size != before) changed = true
    // 4) الكرة البيضاء
    if (cueBall != null) {
      val ct = tracks.minByOrNull { hypot(it.x - cueBall.x, it.y - cueBall.y) }
      if (ct != null && hypot(ct.x - cueBall.x, ct.y - cueBall.y) <= tol + 0.5f * rr) {
        if (cueId != ct.id) changed = true
        cueId = ct.id
      }
    }
    for (t in tracks) if (t.id == cueId) t.type = Analyzer.T_CUE else if (t.type == Analyzer.T_CUE) t.type = Analyzer.T_UNKNOWN
    if (tracks.none { it.id == cueId }) { cueId = -1 }
    moved = movedN
    if (changed) version++
    return changed
  }

  fun setTable(c: Calib, pk: List<Pk>, rr: Float) {
    val tableMoved = cal == null || abs(c.l - cal!!.l) > 3f || abs(c.r - cal!!.r) > 3f || abs(c.t - cal!!.t) > 3f || abs(c.b - cal!!.b) > 3f ||
      pockets.size != pk.size || pk.indices.any { hypot(pk[it].x - pockets[it].x, pk[it].y - pockets[it].y) > 4f }
    if (tableMoved) { cal = c; pockets = pk; version++ }
    r = rr
    lx = c.l + rr; hx = c.r - rr; ly = c.t + rr; hy = c.b - rr
  }

  fun selShot(): Shot? = shots.firstOrNull { it.key == selKey } ?: shots.firstOrNull()
  fun selIndex(): Int = shots.indexOfFirst { it.key == selKey }.let { if (it < 0) 0 else it }

  fun select(i: Int) { if (shots.isEmpty()) return; selKey = shots[((i % shots.size) + shots.size) % shots.size].key }
  fun selectNext() { if (shots.isNotEmpty()) select(selIndex() + 1) }
}
