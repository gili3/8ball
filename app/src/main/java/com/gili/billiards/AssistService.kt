package com.gili.billiards
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.util.DisplayMetrics
import android.view.*
import android.widget.Toast
import android.view.WindowManager.LayoutParams.*

class AssistService : Service() {
  companion object { @Volatile var running = false }

  private lateinit var wm: WindowManager
  private lateinit var view: OverlayView
  private lateinit var bubble: Bubble
  private lateinit var nm: NotificationManager
  private lateinit var nb: Notification.Builder
  private var proj: MediaProjection? = null
  private var vd: VirtualDisplay? = null
  private var reader: ImageReader? = null
  private val h = Handler(Looper.getMainLooper())
  private var w = 0; private var sh = 0
  private var last: IntArray? = null; private var lgw = 0; private var lgh = 0
  private var busy = false; private var gen = 0
  private var paused = false
  private var lastAnalysis = 0L
  private var msg = "جارٍ التحليل..."
  private val prefs by lazy { Prefs(this) }
  private val scene = Scene()                 // المشهد الدائم: لا يُمسح عند تحريك الكرات، يتحدّث تدريجياً فقط
  private lateinit var panel: AimPanel
  private var failStreak = 0                  // تحليلات فاشلة متتالية (لا نمسح المشهد إلا بعد غياب طويل جداً)
  // نسختان من الإطار بالدقة الكاملة (واحدة يقرؤها التحليل والأخرى يكتبها المؤقت)
  private val raws = arrayOfNulls<ByteArray>(2)
  private var rawCur = -1; private var rawInUse = -1
  private var rawRs = 0; private var rawPs = 4; private var rawW = 0; private var rawH = 0
  private var calibrating = false
  private var calibView: CalibView? = null
  private var lastGroup = -1
  private val overrides = ArrayList<Ov>()   // تصحيحات يدوية لأنواع الكرات (تُمسح عند ضربة حقيقية)
  private var fixing = false
  private var fixView: FixView? = null
  private var showTable = true               // نُظهر الطاولة المكتشفة لثوانٍ بعد كل معايرة
  private var note = ""                     // ملاحظة تُضاف للحالة (كرات غير مصنّفة)
  override fun onBind(i: Intent?): IBinder? = null

  private fun pi(a: String) = PendingIntent.getService(this, a.hashCode(), Intent(this, AssistService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)

  @Suppress("DEPRECATION")
  private fun token(i: Intent): Intent? =
    if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra("d", Intent::class.java) else i.getParcelableExtra<Intent>("d")

  override fun onStartCommand(i: Intent?, f: Int, s: Int): Int {
    if (i == null || i.action == "stop") { stopSelf(); return START_NOT_STICKY }
    if (i.action == "next") { if (running) next(); return START_NOT_STICKY }
    if (i.action == "toggle") { if (running) togglePause(); return START_NOT_STICKY }
    if (proj != null) return START_NOT_STICKY
    nm = getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel("a", "المساعد", NotificationManager.IMPORTANCE_LOW))
    @Suppress("DEPRECATION")
    nb = Notification.Builder(this, "a").setSmallIcon(R.drawable.ic_stat).setContentTitle("مساعد بلياردو")
      .setContentText(msg).setOnlyAlertOnce(true)
      .addAction(android.R.drawable.ic_media_next, "الضربة التالية", pi("next"))
      .addAction(android.R.drawable.ic_delete, "إيقاف", pi("stop"))
    if (Build.VERSION.SDK_INT >= 29) startForeground(1, nb.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    else startForeground(1, nb.build())
    val t = token(i)
    if (t == null) { stopSelf(); return START_NOT_STICKY }
    try {
      proj = getSystemService(MediaProjectionManager::class.java).getMediaProjection(i.getIntExtra("c", 0), t)
      proj!!.registerCallback(object : MediaProjection.Callback() {
        override fun onStop() { h.post { stopSelf() } }
      }, h)
      wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
      view = OverlayView(this)
      view.scene = scene
      val lp = WindowManager.LayoutParams(-1, -1, TYPE_APPLICATION_OVERLAY,
        FLAG_NOT_TOUCHABLE or FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT)
      lp.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS else LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
      wm.addView(view, lp)
      panel = AimPanel(this, wm, { size() }, prefs) { k -> if (k < 0) next() else { scene.select(k); refreshViews() } }
      panel.scene = scene
      bubble = Bubble(this, wm, { size() }, { togglePause() }, { next() }, { stopSelf() }, { }, prefs, { applySettings(); val (t, c) = describe(); status(t, c) }, { toggleCalib() }, { startFix() }, { togglePanel() }, { toggleMode() })
      bubble.show()
      applySettings()
      if (prefs.panelOn) panel.show()
      setupDisplay()
      running = true
      status(msg, Bubble.AMBER)
      h.postDelayed(::tick, 800)
    } catch (e: Throwable) {
      stopSelf()
    }
    return START_NOT_STICKY
  }

  @Suppress("DEPRECATION")
  private fun size(): Pair<Int, Int> {
    if (Build.VERSION.SDK_INT >= 30) { val b = wm.maximumWindowMetrics.bounds; return b.width() to b.height() }
    val dm = DisplayMetrics(); wm.defaultDisplay.getRealMetrics(dm); return dm.widthPixels to dm.heightPixels
  }

  // يتكيف مع تدوير الشاشة (اللعبة غالباً أفقية)
  private fun setupDisplay() {
    val (nw, nh) = size(); w = nw; sh = nh
    val dpi = resources.displayMetrics.densityDpi
    val old = reader
    val nr = ImageReader.newInstance(w, sh, PixelFormat.RGBA_8888, 2)
    reader = nr
    if (vd == null) vd = proj!!.createVirtualDisplay("v", w, sh, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, nr.surface, null, null)
    else { vd!!.resize(w, sh, dpi); vd!!.surface = nr.surface }
    old?.close()
    last = null; rawCur = -1; gen++
    // تغيّر اتجاه الشاشة يغيّر كل الإحداثيات، فهنا فقط نعيد ضبط المشهد
    scene.clearAll(); overrides.clear(); showTable = true; failStreak = 0
    if (::panel.isInitialized) panel.clamp()
    refreshViews()
  }

  private var lastStatus = ""; private var lastStatusCol = 0
  private fun status(t: String, color: Int) {
    if (t == lastStatus && color == lastStatusCol) return   // لا نُرسل إشعاراً كل 0.4 ثانية لنفس النص
    lastStatus = t; lastStatusCol = color
    msg = t
    if (::bubble.isInitialized) bubble.setStatus(t, color)
    if (::nm.isInitialized) nm.notify(1, nb.setContentText(t).build())
  }

  // تغيير المجموعة يعيد حساب الضربات من المشهد الحالي فوراً — بلا مسح ولا انتظار تحليل جديد
  private fun applySettings() {
    if (prefs.group != lastGroup) {
      lastGroup = prefs.group
      scene.group = prefs.group
      if (scene.has()) { scene.selKey = -1; Planner.replan(scene, SystemClock.uptimeMillis()); updateAim() }
      refreshViews()
    }
  }

  private fun describe(): Pair<String, Int> {
    val s = scene.shots
    if (s.isEmpty()) return msg to Bubble.AMBER
    val k = scene.selIndex(); val x = s[k]
    val head = "ضربة ${k + 1}/${s.size}"
    return ("$head | قطع ${x.cut.toInt()}° | قوة ${x.power}%" + (if (x.bx.isNaN()) "" else " | ارتداد") + (if (x.scratch) " | ⚠ البيضاء" else "") + note) to Bubble.GREEN
  }

  private fun refreshViews() {
    view.scene = scene; view.aimText = panelAimText; view.aimCol = panelAimCol; view.invalidate()
    if (::panel.isInitialized) { panel.aimText = panelAimText; panel.aimCol = panelAimCol; panel.refresh() }
  }

  private var panelAimText = ""; private var panelAimCol = Color.WHITE

  private fun next() {
    if (scene.shots.isEmpty()) return
    scene.selectNext()
    Planner.refreshAim(scene, SystemClock.uptimeMillis()); updateAim()
    val (t, c) = describe(); status(t, c)
  }

  private fun togglePanel() {
    prefs.panelOn = !prefs.panelOn
    if (prefs.panelOn) panel.show() else panel.hide()
    bubble.update()
  }

  // نمسح المشهد فقط عند: إيقاف مؤقت، معايرة جديدة، تدوير الشاشة، أو غياب اللعبة طويلاً
  private fun resetScene(text: String? = null) {
    scene.clearAll(); panelAimText = ""; note = ""; failStreak = 0
    if (text != null) { scene.status = text; status(text, Bubble.AMBER) }
    refreshViews()
  }

  private fun togglePause() {
    paused = !paused
    bubble.setPaused(paused)
    if (paused) {
      resetScene("متوقف مؤقتاً"); last = null; rawCur = -1
      status("متوقف مؤقتاً", Bubble.GRAY)
    } else {
      lastAnalysis = 0L
      status("جارٍ التحليل...", Bubble.AMBER)
    }
  }

  // اللعبة ترسم باستمرار (مؤقت اللاعب مثلاً) فلا ننتظر «سكون الشاشة»:
  // نحلل آخر إطار كل ~0.7 ثانية، ونعرض الضربات فقط حين تستقر الكرات في مكانها
  private fun tick() {
    try {
      val (nw, nh) = size()
      if (nw != w || nh != sh) setupDisplay()
      val now = SystemClock.uptimeMillis()
      val img = reader?.acquireLatestImage()
      if (img != null) {
        try {
          if (!paused && !calibrating && !fixing) {
            val p = img.planes[0]; val buf = p.buffer; val rs = p.rowStride; val ps = p.pixelStride
            val S = Analyzer.S; val gw = w / S; val gh = sh / S
            val arr = IntArray(gw * gh)
            for (y in 0 until gh) {
              val ro = y * S * rs
              for (x in 0 until gw) {
                val o = ro + x * S * ps
                arr[y * gw + x] = Color.rgb(buf.get(o).toInt() and 255, buf.get(o + 1).toInt() and 255, buf.get(o + 2).toInt() and 255)
              }
            }
            // نسخة بالدقة الكاملة لتحسين المراكز وتصنيف الكرات وقراءة خط التصويب
            val need = rs * sh
            val t = if (rawInUse == 0) 1 else 0
            var a = raws[t]
            if (a == null || a.size != need) { a = ByteArray(need); raws[t] = a }
            buf.position(0); buf.get(a, 0, minOf(buf.remaining(), need))
            rawCur = t; rawRs = rs; rawPs = ps; rawW = w; rawH = sh
            last = arr; lgw = gw; lgh = gh
          }
        } finally { img.close() }
      }
      if (!paused && !calibrating && !fixing && !busy && last != null && rawCur >= 0 && now - lastAnalysis > (if (scene.has()) 400 else 700)) {
        lastAnalysis = now; busy = true
        val a = last!!; val g = gen; val gw = lgw; val gh = lgh
        val S = Analyzer.S
        // نتجاهل الزر العائم ونافذة التصويب حتى لا تُحسبا ككرات
        val ex = ArrayList<Rect>()
        val r0 = bubble.screenRect(); ex.add(Rect(r0.left / S - 1, r0.top / S - 1, r0.right / S + 2, r0.bottom / S + 2))
        if (panel.isShown()) { val r1 = panel.rect(); ex.add(Rect(r1.left / S - 1, r1.top / S - 1, r1.right / S + 2, r1.bottom / S + 2)) }
        val fi = rawCur; rawInUse = fi
        val fr = Full(raws[fi]!!, rawRs, rawPs, rawW, rawH, fi)
        val cal = prefs.calib(w, sh); val grp = prefs.group; val ovs = ArrayList(overrides)
        val hint = scene.cue()?.let { it.x to it.y }
        val ah = if (scene.aimIsLive) scene.aimAngle else Float.NaN
        Thread {
          val r: Analysis = try { Analyzer.analyze(a, gw, gh, ex, cal, grp, fr, hint, ovs, ah) } catch (e: Throwable) { Analysis("تعذّر التحليل") }
          h.post { rawInUse = -1; onResult(r, g) }
        }.start()
      }
    } catch (e: Throwable) { busy = false }
    h.postDelayed(::tick, 300)
  }

  // ===== التحديث الذكي =====
  // نتيجة التحليل تُدمج في المشهد الدائم: الكرات الساكنة لا تُمَس، والمتحرّكة فقط تُحدَّث، ثم يُعاد التخطيط هندسياً
  // (سريع، بلا معالجة صور). فشل التحليل أو اختفاء خط اللعبة لحظياً لا يمسح شيئاً.
  private fun onResult(r: Analysis, g: Int) {
    busy = false
    if (paused || g != gen || !running || calibrating || fixing) return
    val now = SystemClock.uptimeMillis()
    val cu = r.calUsed
    if (r.pts.isEmpty() || r.r <= 0f || cu == null) {
      failStreak++
      scene.status = r.msg
      if (!scene.has()) status(r.msg, Bubble.AMBER)
      // اللعبة غابت فعلاً (حوالي 16 ثانية): لا نترك خطوطاً معلّقة فوق تطبيقات أخرى
      if (failStreak >= 40 && scene.has()) resetScene(r.msg)
      else refreshViews()
      return
    }
    failStreak = 0
    if (showTable) {
      showTable = false
      view.table = cu; view.tableUntil = now + 3500; view.invalidate()
      h.postDelayed({ view.invalidate() }, 3600)
    }
    val v0 = scene.version
    scene.setTable(cu, r.pk, r.r)
    scene.merge(r.balls, r.cue, r.r, true)
    // ضربة حقيقية (كرتان أو أكثر تحرّكتا دفعة واحدة): تصحيحات 🛠 القديمة لم تعد صالحة
    if (scene.moved >= 2 && overrides.isNotEmpty()) overrides.clear()
    scene.unknown = r.unknown
    scene.lastUpdate = now
    // خط اتجاه البيضاء: الحي من اللعبة، وإلا نحتفظ بآخر زاوية 2.5 ثانية، وإلا يُرسم الاتجاه المقترح — لا يغيب أبداً
    if (!r.aim.isNaN()) { scene.aimAngle = r.aim; scene.aimAt = now; scene.aimIsLive = true }
    else if (!scene.aimAngle.isNaN() && now - scene.aimAt > 2500) { scene.aimAngle = Float.NaN; scene.aimIsLive = false }
    if (scene.version != v0) {
      Planner.replan(scene, now)
      note = if (scene.unknown > 0) " | ⚠ ${scene.unknown} كرة غير مصنّفة (🛠)" else ""
      if (scene.shots.isEmpty()) {
        scene.status = if (r.msg.isNotEmpty()) r.msg else "لا توجد ضربة واضحة"
        status(scene.status, Bubble.AMBER)
      } else { val (t, c) = describe(); status(t, c) }
    } else {
      Planner.refreshAim(scene, now)
    }
    updateAim()
    if (scene.shots.isNotEmpty() && scene.version == v0) { val (t, c) = describe(); status(t, c) }
  }

  // ===== تصحيح التصويب: الفرق بين زاوية خط اللعبة والضربة المقترحة =====
  private fun updateAim() {
    val s = scene.selShot(); val cue = scene.cue()
    var txt = ""; var col = Bubble.GREEN
    if (s != null && cue != null && !scene.aimAngle.isNaN()) {
      val want = Math.atan2((s.gy - cue.y).toDouble(), (s.gx - cue.x).toDouble())
      var dd = Math.toDegrees(scene.aimAngle.toDouble() - want)
      while (dd > 180) dd -= 360
      while (dd < -180) dd += 360
      val a = Math.abs(dd)
      if (a < 0.35) txt = "✅ التصويب ممتاز"
      else if (a <= 25) {
        // الشاشة y للأسفل: فرق موجب = خطك مع عقارب الساعة عن المطلوب، فأدره عكسها
        txt = String.format(java.util.Locale.US, "%s %.1f°", if (dd > 0) "أدر عكس عقارب الساعة" else "أدر مع عقارب الساعة", a)
        col = if (a < 1.5) Bubble.GREEN else Bubble.AMBER
      }
    }
    panelAimText = txt; panelAimCol = col
    refreshViews()
  }

  // ===== المعايرة =====
  // 📌 ثابتة (الافتراضي) ⇄ 🔍 تلقائية؛ المعايرة اليدوية (🎯) تتفوق عليهما إن كانت فعّالة
  private fun toggleMode() {
    prefs.autoCal = !prefs.autoCal
    val manual = prefs.calibStr != null
    Toast.makeText(this, (if (prefs.autoCal) "المعايرة التلقائية 🔍" else "المعايرة الثابتة 📌") + (if (manual) " (المعايرة اليدوية ما زالت فعّالة — اضغط 🎯 لإلغائها)" else ""), Toast.LENGTH_LONG).show()
    showTable = true; resetScene(); lastAnalysis = 0L
    bubble.update()
  }

  // تلقائية افتراضياً؛ 🎯 يبدأ معايرة يدوية، وضغطه ثانية (والمعايرة اليدوية فعّالة) يعيد التلقائية
  private fun toggleCalib() {
    if (prefs.calibStr != null) {
      prefs.calibStr = null
      Toast.makeText(this, if (prefs.autoCal) "عادت المعايرة التلقائية" else "عادت المعايرة الثابتة", Toast.LENGTH_SHORT).show()
      showTable = true; resetScene(); lastAnalysis = 0L
      bubble.update()
    } else startCalibration()
  }

  private fun startCalibration() {
    if (calibView != null || fixView != null || !::wm.isInitialized) return
    bubble.collapsePanel()
    resetScene()
    calibrating = true
    val cv = CalibView(this, { p -> finishCalibration(p) }, { endCalibration() })
    val lp = WindowManager.LayoutParams(-1, -1, TYPE_APPLICATION_OVERLAY,
      FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT)
    lp.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS else LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    wm.addView(cv, lp); calibView = cv
  }

  private fun endCalibration() {
    calibView?.let { runCatching { wm.removeView(it) } }
    calibView = null; calibrating = false
    lastAnalysis = 0L
    status("جارٍ التحليل...", Bubble.AMBER)
  }

  private fun finishCalibration(p: FloatArray) {
    // 0..11 إحداثيات الجيوب الستة، ثم y العليا، y السفلى، x اليسرى، x اليمنى
    val t = p[13]; val b = p[15]; val l = p[16]; val r = p[18]
    if (t >= b || l >= r) { Toast.makeText(this, "لمسات الحواف غير منطقية، أعد المعايرة", Toast.LENGTH_LONG).show(); endCalibration(); return }
    prefs.calibStr = Calib(w, sh, p.copyOfRange(0, 12), l, t, r, b).encode()
    Toast.makeText(this, "تمت المعايرة اليدوية ✅ (اضغط 🎯 لإلغائها)", Toast.LENGTH_LONG).show()
    showTable = true
    endCalibration()
    bubble.update()
    bubble.setStatus(msg, Bubble.AMBER)
    refreshViews()
  }

  // ===== التصحيح اليدوي لأنواع الكرات =====
  private fun startFix() {
    if (fixView != null || calibView != null || !::wm.isInitialized) return
    val fb = Planner.balls(scene)
    if (fb.isEmpty() || scene.r <= 0f) { Toast.makeText(this, "لا توجد كرات محلَّلة بعد — انتظر ثانية", Toast.LENGTH_SHORT).show(); return }
    val fr = scene.r
    bubble.collapsePanel()
    fixing = true
    val fv = FixView(this, fb, fr, { o -> finishFix(o, fr) }, { endFix() })
    val lp = WindowManager.LayoutParams(-1, -1, TYPE_APPLICATION_OVERLAY,
      FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT)
    lp.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS else LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    wm.addView(fv, lp); fixView = fv
  }

  private fun endFix() {
    fixView?.let { runCatching { wm.removeView(it) } }
    fixView = null; fixing = false
    lastAnalysis = 0L
  }

  private fun finishFix(n: List<Ov>, r: Float) {
    for (o in n) overrides.removeAll { Math.hypot((it.x - o.x).toDouble(), (it.y - o.y).toDouble()) < 0.9 * r }
    overrides.addAll(n)
    endFix()
    // المشهد يبقى ظاهراً؛ التحليل التالي يطبّق التصحيح فيتحدّث نوع الكرة المعنيّة فقط
    lastAnalysis = 0L
    status("جارٍ التحليل...", Bubble.AMBER)
  }

  override fun onDestroy() {
    running = false
    h.removeCallbacksAndMessages(null)
    calibView?.let { runCatching { wm.removeView(it) } }
    fixView?.let { runCatching { wm.removeView(it) } }
    if (::bubble.isInitialized) bubble.hide()
    if (::panel.isInitialized) panel.hide()
    if (::view.isInitialized) runCatching { wm.removeView(view) }
    vd?.release(); reader?.close(); proj?.stop()
    super.onDestroy()
  }
}
