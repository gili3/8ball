package com.gili.billiards
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.provider.MediaStore
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.io.FileOutputStream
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
  // busy يُقرأ ويُكتب من الخيط الرئيسي فقط (tick و onResult عبر h.post): لا يبدأ تحليل جديد قبل انتهاء السابق
  private var busy = false; private var gen = 0
  // خيط واحد دائم للتحليل: يضمن عملية تحليل واحدة فقط في أي لحظة، بدل إنشاء Thread جديد لكل تحليل
  private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
    Thread(r, "billiards-analyzer").apply { isDaemon = true }
  }
  // خيط منفصل لمهام الحفظ (لقطة التشخيص) حتى لا تؤخّر التحليل
  private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
    Thread(r, "billiards-io").apply { isDaemon = true }
  }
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
  // ثلاث نسخ من الإطار المصغّر تُدوَّر بدل تخصيص IntArray جديد كل 300ms: الحالي، والذي يقرؤه التحليل، والتالي
  private val smalls = arrayOfNulls<IntArray>(3)
  private var smallCur = -1; private var smallInUse = -1
  private var rawRs = 0; private var rawPs = 4; private var rawW = 0; private var rawH = 0
  private var calibrating = false
  private var calibView: CalibView? = null
  private var lastGroup = -1
  private val overrides = ArrayList<Ov>()   // تصحيحات يدوية لأنواع الكرات (تُمسح عند ضربة حقيقية)
  private var fixing = false
  private var fixView: FixView? = null
  private var showTable = true               // نُظهر الطاولة المكتشفة لثوانٍ بعد كل معايرة
  // دور اللعب (من الإطار الأخضر حول الصورة) وتجميد الخطوط أثناء حركة الكرات
  private var oppStreak = 0; private var opponentTurn = false; private var oppShown = false
  private var prevSmall: IntArray? = null; private var changedSince = true; @Volatile private var lastMs = 0L
  private var settleAt = 0L; private var pendingReplan = false; private var planAt = 0L
  private var pendingAim = Float.NaN; private var pendingAimAt = 0L
  private val calLock = CalLock()          // قفل المعايرة التلقائية (وسيط عدة إطارات)
  private val rSamples = ArrayList<Float>(); private var rLocked = 0f   // قفل نصف قطر الكرة
  private var tableModel: TableModel? = null              // آخر نموذج طاولة متسق (للتشخيص)
  private var lastLearn = 0L
  private val shotLog by lazy { ShotLog(this) }   // تسجيل بيانات التدريب (إن فُعّل)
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
    Physics.eN = prefs.eN
    Physics.restoreAxes(if (prefs.eX > 0f) prefs.eX else Float.NaN, if (prefs.eY > 0f) prefs.eY else Float.NaN)
    GiliSim.speedAt100 = prefs.speedAt100.toDouble()
    ShotModel.load(File(filesDir, "shotmodel.json"))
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
      panel = AimPanel(this, wm, { size() }, prefs, { k -> if (k < 0) next() else { scene.select(k); Planner.refreshAim(scene, SystemClock.uptimeMillis()); updateAim(); val (t, c) = describe(); status(t, c) } }, { id -> pickTarget(id) }, { m -> setRoute(m) })
      panel.scene = scene
      bubble = Bubble(this, wm, { size() }, { togglePause() }, { next() }, { stopSelf() }, { }, prefs, { applySettings(); val (t, c) = describe(); status(t, c) }, { toggleCalib() }, { startFix() }, { togglePanel() }, { toggleMode() }, { captureDebug() }, { toggleTurn() }, { setRoute((scene.routeMode + 1) % 3) }, { startPick() })
      bubble.show()
      applySettings()
      setupDisplay()
      running = true
      status(msg, Bubble.AMBER)
      h.postDelayed(::tick, 800)
    } catch (e: Exception) {
      Diag.e("onStartCommand", e)
      Toast.makeText(this, "تعذّر تشغيل المساعد", Toast.LENGTH_LONG).show()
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
    calLock.reset(); rSamples.clear(); rLocked = 0f; tableModel = null
    if (::panel.isInitialized) panel.clamp()
    if (::bubble.isInitialized) bubble.clamp()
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

  // تلميح تعويض الانحراف: ندير التصويب قليلاً (أقل من 2°) إن أنجحت المحاكاة الضربة بذلك
  private fun throwHint(x: Shot): String {
    val d = Math.toDegrees(x.throwAdj)
    if (Math.abs(d) < 0.2) return ""
    return " | عوّض " + (if (d > 0) "مع" else "عكس") + " عقارب الساعة " + "%.1f".format(Math.abs(d)) + "°"
  }

  private fun describe(): Pair<String, Int> {
    val s = scene.shots
    if (s.isEmpty()) return msg to Bubble.AMBER
    val k = scene.selIndex(); val x = s[k]
    val head = (if (scene.manualTarget >= 0) "🎯 يدوي | " else "") + (if (scene.routeMode == 1) "[مباشر] " else if (scene.routeMode == 2) "[ارتداد] " else "") + "ضربة ${k + 1}/${s.size}"
    return ("$head | قطع ${x.cut.toInt()}° | قوة ${x.power}%" + (if (x.bx.isNaN()) "" else " | ارتداد " + Planner.wallName(x.wall) + " " + Planner.bankAngle(x).toInt() + "°") + (if (x.scratch) " | ⚠ البيضاء" else "") + throwHint(x) + note) to Bubble.GREEN
  }

  private fun refreshViews() {
    if (::bubble.isInitialized) bubble.setRouteLabel(scene.routeMode)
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

  // اختيار كرة الهدف يدوياً بلمسها في نافذة التصويب (لمس المحدَّدة أو البيضاء = رجوع للاقتراح التلقائي).
  // بعد اللمس نتجاهل خط التصويب القديم حتى يتحرك خط اللعبة فعلاً (وإلا يعيدك التصويب القديم للكرة السابقة)
  private fun pickTarget(id: Int) {
    scene.aimIgnoreAngle = if (scene.aimIsLive) scene.aimAngle else Float.NaN
    applyTarget(if (id == scene.cueId || id == scene.manualTarget) -1 else id, fromAim = false)
  }

  // يطبّق اختيار الكرة: يعيد نوع المسار إلى «تلقائي» (كرة جديدة = مسار جديد) ثم يعيد الحساب.
  // fromAim: اختيار من التصويب؛ إن لم يوجد للكرة مسار صالح نُبقي الاختيار السابق بدل إظهار شاشة فارغة.
  private fun applyTarget(id: Int, fromAim: Boolean) {
    val now = SystemClock.uptimeMillis()
    val prevManual = scene.manualTarget; val prevRoute = scene.routeMode; val prevSel = scene.selKey
    scene.manualTarget = id; scene.routeMode = 0
    scene.selKey = -1
    if (scene.has()) Planner.replan(scene, now)
    if (fromAim && scene.shots.isEmpty()) {
      scene.manualTarget = prevManual; scene.routeMode = prevRoute; scene.selKey = prevSel
      if (scene.has()) Planner.replan(scene, now)
      updateAim(); refreshViews()
      return
    }
    updateAim()
    if (scene.shots.isEmpty()) {
      val t = if (scene.manualTarget >= 0) "🎯 لا توجد ضربة لهذه الكرة — المس كرة أخرى" else "لا توجد ضربة واضحة"
      scene.status = t; status(t, Bubble.AMBER)
    } else { val (t, c) = describe(); status(t, c) }
    refreshViews()
  }

  // وضع اللمس: طبقة شفافة تلتقط لمسة واحدة على كرة في شاشة اللعبة، ثم تُغلق (أو بعد 8 ثوانٍ)
  private var pickView: PickView? = null
  private fun startPick() {
    if (pickView != null || !::wm.isInitialized) return
    if (!scene.has()) { Toast.makeText(this, "لا توجد كرات محلَّلة بعد — انتظر ثانية", Toast.LENGTH_SHORT).show(); return }
    val pv = PickView(this, scene, { id -> endPick(); pickTarget(id) }, { endPick() })
    val lp = WindowManager.LayoutParams(-1, -1, TYPE_APPLICATION_OVERLAY,
      FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT)
    lp.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS else LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    wm.addView(pv, lp); pickView = pv
    h.postDelayed({ if (pickView === pv) endPick() }, 8000)
  }

  private fun endPick() {
    pickView?.let { runCatching { wm.removeView(it) } }
    pickView = null
  }

  // نوع مسار الكرة الهدف: 0 تلقائي • 1 مباشر فقط • 2 ارتداد (جدار) فقط
  private fun setRoute(mode: Int) {
    scene.routeMode = mode.coerceIn(0, 2)
    scene.selKey = -1
    if (scene.has()) Planner.replan(scene, SystemClock.uptimeMillis())
    updateAim()
    if (scene.shots.isEmpty()) {
      val t = if (scene.noShot.isNotEmpty()) scene.noShot else "لا توجد ضربة واضحة"
      scene.status = t; status(t, Bubble.AMBER)
    } else { val (t, c) = describe(); status(t, c) }
    refreshViews()
  }

  // التصويب نحو كرة = اختيارها هدفاً: يجب أن يثبت خط اللعبة على كرة غير المحدَّدة نحو 0.8 ثانية،
  // وأن يكون قد تحرّك عن آخر لمسة يدوية. لا نفعل شيئاً أثناء حركة الكرات.
  private fun aimPick(now: Long) {
    if (scene.frozen || !scene.aimIsLive || scene.cueId < 0) return
    val id = Planner.aimedBall(scene)
    if (id < 0) { scene.aimPickId = -1; return }
    if (!scene.aimIgnoreAngle.isNaN()) {
      if (angDiff(scene.aimAngle, scene.aimIgnoreAngle) < 1.5) return
      scene.aimIgnoreAngle = Float.NaN
    }
    val cur = scene.selShot()?.let { it.key / 100 } ?: -1
    if (id == cur) { scene.aimPickId = id; scene.aimPickSince = Long.MAX_VALUE; return }
    if (id != scene.aimPickId) { scene.aimPickId = id; scene.aimPickSince = now; return }
    if (now - scene.aimPickSince < 800L) return          // لم يثبت بعد (أو جرّبناه ولا مسار له: Long.MAX_VALUE)
    scene.aimPickSince = Long.MAX_VALUE                  // نجرّب مرة واحدة لكل ثبات؛ لا إعادة محاولة حتى يتحرك التصويب
    applyTarget(id, fromAim = true)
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
            val need0 = gw * gh
            var si = 0
            while (si == smallCur || si == smallInUse) si++
            var arr = smalls[si]
            if (arr == null || arr.size != need0) { arr = IntArray(need0); smalls[si] = arr }
            smallCur = si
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
            updateTurn(arr, gw, gh)
            if (frameChanged(arr, gw, gh)) changedSince = true
          }
        } finally { img.close() }
      }
      if (!paused && prefs.turnOnly && opponentTurn) {
        if (!oppShown) { oppShown = true; resetScene("دور الخصم"); status("دور الخصم ⏳", Bubble.GRAY) }
      } else if (oppShown) {
        oppShown = false; lastAnalysis = 0L; status("جارٍ التحليل...", Bubble.AMBER)
      }
      if (!paused && !(prefs.turnOnly && opponentTurn) && !calibrating && !fixing && pickView == null && !busy && last != null && rawCur >= 0 && now - lastAnalysis > (if (scene.has()) 400 else 700) && (changedSince || now - lastAnalysis > 3000)) {
        lastAnalysis = now; busy = true; changedSince = false
        val a = last!!; val g = gen; val gw = lgw; val gh = lgh
        smallInUse = smallCur
        val S = Analyzer.S
        // نتجاهل الزر العائم ونافذة التصويب حتى لا تُحسبا ككرات
        val ex = ArrayList<Rect>()
        val r0 = bubble.screenRect(); ex.add(Rect(r0.left / S - 1, r0.top / S - 1, r0.right / S + 2, r0.bottom / S + 2))
        if (panel.isShown()) { val r1 = panel.rect(); ex.add(Rect(r1.left / S - 1, r1.top / S - 1, r1.right / S + 2, r1.bottom / S + 2)) }
        val fi = rawCur; rawInUse = fi
        val fr = Full(raws[fi]!!, rawRs, rawPs, rawW, rawH, fi)
        val cal = prefs.calib(w, sh) ?: (if (prefs.autoCal) calLock.locked else null); val grp = prefs.group; val ovs = ArrayList(overrides)
        val hint = scene.cue()?.let { it.x to it.y }
        val ah = if (scene.aimIsLive) scene.aimAngle else Float.NaN
        analysisExecutor.execute {
          val t0 = SystemClock.uptimeMillis()
          val r: Analysis = try {
            Analyzer.analyze(a, gw, gh, ex, cal, grp, fr, hint, ovs, ah)
          } catch (e: OutOfMemoryError) {
            Analyzer.releaseScratch(); Diag.e("analyze", e); Analysis("نفدت الذاكرة أثناء التحليل")
          } catch (e: Exception) {
            Diag.e("analyze", e); Analysis("تعذّر التحليل")
          }
          lastMs = SystemClock.uptimeMillis() - t0
          h.post { rawInUse = -1; smallInUse = -1; onResult(r, g) }
        }
      }
    } catch (e: Exception) { Diag.e("tick", e); busy = false }
    h.postDelayed(::tick, 300)
  }

  // ===== التحديث الذكي =====
  // نتيجة التحليل تُدمج في المشهد الدائم: الكرات الساكنة لا تُمَس، والمتحرّكة فقط تُحدَّث، ثم يُعاد التخطيط هندسياً
  // (سريع، بلا معالجة صور). فشل التحليل أو اختفاء خط اللعبة لحظياً لا يمسح شيئاً.
  private fun onResult(r: Analysis, g: Int) {
    busy = false
    if (paused || g != gen || !running || calibrating || fixing || (prefs.turnOnly && opponentTurn)) return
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
      if (prefs.autoCal || prefs.calibStr != null) {   // المعايرة الثابتة معروفة سلفاً: لا داعي لإظهارها
        view.table = cu; view.tableUntil = now + 3500; view.invalidate()
        h.postDelayed({ view.invalidate() }, 3600)
      }
    }
    if (prefs.autoCal && prefs.calibStr == null && calLock.locked == null) calLock.add(cu)
    // نموذج الطاولة الموحَّد: يتحقق من اتساق الحدود/الجيوب/نصف القطر ويصحّح التذبذب الصغير (جيوب متناظرة، نصف قطر ضمن المتوقع)
    val model = TableModel.build(cu, r.pk, stableR(r.r, cu))
    tableModel = model
    val rr = model.r
    val v0 = scene.version
    scene.setTable(model.cal, model.pockets, rr)
    scene.merge(r.balls, r.cue, rr, true)
    // ضربة حقيقية (كرتان أو أكثر تحرّكتا دفعة واحدة): تصحيحات 🛠 القديمة لم تعد صالحة
    if (scene.moved >= 2 && overrides.isNotEmpty()) overrides.clear()
    // ضربة حقيقية: اختيارك اليدوي (كرة/نوع مسار) انتهى؛ يعود الاقتراح التلقائي للدور التالي
    if (scene.moved >= 2) { scene.manualTarget = -1; scene.routeMode = 0; scene.aimIgnoreAngle = Float.NaN; scene.aimPickId = -1 }
    scene.unknown = r.unknown
    // تجارب الفيزياء: عيّنة معامل ارتداد من خط اللعبة (كرات ساكنة، مرة كل 0.7 ث)
    if (!r.eSample.isNaN() && !scene.frozen && moved0(scene) && now - lastLearn > 700) {
      lastLearn = now
      if (Physics.addEsample(r.eSample, r.eAxis)) {
        prefs.eN = Physics.eN
        prefs.eX = if (Physics.sampleCountX >= 8) Physics.eX else 0f      // لا نحفظ محوراً لم يُقَس فعلاً
        prefs.eY = if (Physics.sampleCountY >= 8) Physics.eY else 0f
        pendingReplan = true
      }
    }
    scene.lastUpdate = now
    // خط اتجاه البيضاء: الحي من اللعبة، وإلا نحتفظ بآخر زاوية 2.5 ثانية، وإلا يُرسم الاتجاه المقترح — لا يغيب أبداً
    if (!r.aim.isNaN()) {
      val old = scene.aimAngle
      if (old.isNaN() || !scene.aimIsLive || now - scene.aimAt > 1200) { scene.aimAngle = r.aim; scene.aimAt = now; pendingAim = Float.NaN }
      else {
        val d = angDiff(r.aim, old)
        if (d < 0.12) scene.aimAt = now                      // ضجيج صغير: نُبقي الزاوية المستقرة
        else if (d < 1.5) { scene.aimAngle = old + 0.6f * sdiff(r.aim, old); scene.aimAt = now; pendingAim = Float.NaN }   // تنعيم بين الإطارات
        else if (d <= 25) { scene.aimAngle = r.aim; scene.aimAt = now; pendingAim = Float.NaN }
        else if (!pendingAim.isNaN() && now - pendingAimAt < 1500 && angDiff(r.aim, pendingAim) < 3.0) { scene.aimAngle = r.aim; scene.aimAt = now; pendingAim = Float.NaN }
        else { pendingAim = r.aim; pendingAimAt = now }      // قفزة كبيرة: لا نقبلها إلا إن تكررت
      }
      scene.aimIsLive = true
    }
    else if (!scene.aimAngle.isNaN() && now - scene.aimAt > 2500) { scene.aimAngle = Float.NaN; scene.aimIsLive = false }
    // الكرات تتحرك: نُبقي آخر خطوط مستقرة (باهتة) ولا نعيد التخطيط حتى تسكن ~0.7 ثانية
    val moving = scene.moved > 0
    if (moving) settleAt = now + 700
    if (prefs.collect) shotLog.update(scene, moving, now, settleAt)
    if (scene.shots.isNotEmpty() && (moving || now < settleAt)) {
      scene.frozen = true; pendingReplan = true
      updateAim(); return
    }
    // الخطوط ثابتة: لا نعيد التخطيط بسبب العصا أو ضجيج الكشف، إلا (1) لا ضربات بعد، (2) أول 1.5 ث بعد أول تخطيط (اكتمال الكشف)،
    // (3) بعد ضربة حقيقية (الكرات تحرّكت ثم سكنت) — عندها يتجه الأخضر للهدف الجديد
    Planner.refreshAim(scene, now)                    // مسار التصويب الحالي (لمعرفة الكرة التي تُصوّب عليها)
    aimPick(now)                                      // التصويب نحو كرة أخرى بثبات = اختيارها هدفاً
    val fresh = scene.shots.isEmpty() || pendingReplan || scene.frozen
    val need = fresh || (scene.version != v0 && now - planAt < 1500)
    scene.frozen = false; pendingReplan = false
    if (need) {
      if (fresh) planAt = now
      Planner.replan(scene, now)
      note = if (scene.unknown > 0) " | ⚠ ${scene.unknown} كرة غير مصنّفة (🛠)" else ""
      if (scene.shots.isEmpty()) {
        scene.status = if (scene.noShot.isNotEmpty()) scene.noShot else if (r.msg.isNotEmpty()) r.msg else "لا توجد ضربة واضحة"
        status(scene.status, Bubble.AMBER)
      } else { val (t, c) = describe(); status(t, c) }
    } else {
      Planner.refreshAim(scene, now)
    }
    updateAim()
    if (scene.shots.isNotEmpty() && !need) { val (t, c) = describe(); status(t, c) }
  }

  // هل تغيّر منطقة الطاولة عن الإطار السابق؟ (كرة، عصا، خط تصويب). الإطار الثابت لا يحتاج تحليلاً جديداً
  private fun frameChanged(arr: IntArray, gw: Int, gh: Int): Boolean {
    val prev = prevSmall; prevSmall = arr
    if (prev == null || prev.size != arr.size) return true
    val S = Analyzer.S
    val cal = prefs.calib(w, sh)
    val x0 = if (cal != null) (cal.l / S).toInt().coerceAtLeast(0) else 0
    val x1 = if (cal != null) (cal.r / S).toInt().coerceAtMost(gw - 1) else gw - 1
    val y0 = if (cal != null) (cal.t / S).toInt().coerceAtLeast(0) else gh / 6
    val y1 = if (cal != null) (cal.b / S).toInt().coerceAtMost(gh - 1) else gh - 1
    var n = 0
    for (y in y0..y1) for (x in x0..x1) {
      val i = y * gw + x
      val a = arr[i]; val b = prev[i]
      if (a == b) continue
      val d = Math.abs(((a shr 16) and 255) - ((b shr 16) and 255)) + Math.abs(((a shr 8) and 255) - ((b shr 8) and 255)) + Math.abs((a and 255) - (b and 255))
      if (d > 60 && ++n >= 12) return true
    }
    return false
  }

  private fun moved0(s: Scene) = s.moved == 0

  private fun sdiff(a: Float, b: Float): Float {
    val two = (2 * Math.PI).toFloat(); var d = a - b
    while (d > Math.PI) d -= two
    while (d < -Math.PI) d += two
    return d
  }

  // نصف قطر الكرة: وسيط 7 قياسات ضمن المتوقع من عرض الطاولة، ثم يُقفل (لا يتذبذب)
  private fun stableR(rm: Float, cal: Calib): Float {
    if (rLocked > 0f) return rLocked
    val exp = (cal.r - cal.l) * TableCalibrator.BALL_R_RATIO
    if (rm > 0f && rm >= 0.8f * exp && rm <= 1.25f * exp) {
      rSamples.add(rm); if (rSamples.size > 12) rSamples.removeAt(0)
      if (rSamples.size >= 7) { val s = rSamples.sorted(); rLocked = s[s.size / 2]; return rLocked }
    }
    return rm
  }

  private fun angDiff(a: Float, b: Float): Double {
    var d = Math.toDegrees((a - b).toDouble())
    while (d > 180) d -= 360
    while (d < -180) d += 360
    return Math.abs(d)
  }

  // ===== دور اللعب: إطار أخضر حول صورة اللاعب صاحب الدور (يسار = أنت، يمين = الخصم). إحداثيات مقيسة على 2400×1080 =====
  private fun greenRing(arr: IntArray, gw: Int, gh: Int, bx0: Float, by0: Float, bx1: Float, by1: Float): Int {
    val S = Analyzer.S; val sx = w / 2400f; val sy = sh / 1080f
    val x0 = bx0 * sx; val x1 = bx1 * sx; val y0 = by0 * sy; val y1 = by1 * sy
    val ring = 14f * sx
    var n = 0
    for (gy in (y0 / S).toInt().coerceAtLeast(0)..(y1 / S).toInt().coerceAtMost(gh - 1)) {
      val fy = gy * S
      for (gx in (x0 / S).toInt().coerceAtLeast(0)..(x1 / S).toInt().coerceAtMost(gw - 1)) {
        val fx = gx * S
        if (fx - x0 >= ring && x1 - fx >= ring && fy - y0 >= ring && y1 - fy >= ring) continue
        val c = arr[gy * gw + gx]
        val cr = (c shr 16) and 255; val cg = (c shr 8) and 255; val cb = c and 255
        if (cg > 170 && cr < 110 && cb < 110) n++
      }
    }
    return n
  }

  private fun updateTurn(arr: IntArray, gw: Int, gh: Int) {
    val asp = w.toFloat() / sh
    if (asp < 2.15f || asp > 2.3f) { oppStreak = 0; opponentTurn = false; return }   // الإحداثيات مقيسة لهذا التخطيط فقط
    val a = greenRing(arr, gw, gh, 958f, 18f, 1102f, 160f)
    val b = greenRing(arr, gw, gh, 1298f, 18f, 1442f, 160f)
    // الخصم فقط إن ظهر إطاره بوضوح وغاب إطارك، ولمرتين متتاليتين؛ غير ذلك نحلل (لا نخسر ضربتك أبداً)
    if (b >= 25 && a <= 6) oppStreak++ else oppStreak = 0
    opponentTurn = oppStreak >= 2
  }

  private fun toggleTurn() {
    prefs.turnOnly = !prefs.turnOnly
    Toast.makeText(this, if (prefs.turnOnly) "تحليل دورك فقط 👤" else "تحليل كل الأدوار", Toast.LENGTH_SHORT).show()
    lastAnalysis = 0L
    bubble.update()
  }

  // ===== لقطة تشخيص: صورة خام + صورة عليها ما رصده التطبيق، تُحفظان في المعرض (Pictures/8BallAssist) =====
  private fun captureDebug() {
    val fi = rawCur
    val raw = if (fi >= 0) raws[fi] else null
    if (raw == null) { Toast.makeText(this, "لا توجد لقطة بعد — انتظر ثانية", Toast.LENGTH_SHORT).show(); return }
    val src = raw.copyOf(); val rs = rawRs; val ps = rawPs; val bw = rawW; val bh = rawH
    class T(val x: Float, val y: Float, val type: Int)
    val tr = scene.tracks.filter { it.confirmed }.map { T(it.x, it.y, it.type) }
    val r = scene.r; val cal = scene.cal; val pk = scene.pockets.map { it.x to it.y }
    val aim = scene.aimRes?.path; val ghost = scene.aimRes?.let { it.gx to it.gy }
    val sel = scene.selShot()
    val mode = if (prefs.calibStr != null) "manual" else if (prefs.autoCal) "auto" else "fixed"
    val info = "mode=$mode r=${"%.1f".format(r)} balls=${tr.size} shots=${scene.shots.size} aim=" +
      (if (scene.aimAngle.isNaN()) "none" else "%.2f".format(Math.toDegrees(scene.aimAngle.toDouble()))) + (if (scene.aimIsLive) " live" else " saved") +
      " turn=" + (if (opponentTurn) "opp" else "me/unknown") + " frozen=${scene.frozen} ms=$lastMs manual=${scene.manualTarget} lock=${calLock.locked != null} rl=${"%.1f".format(rLocked)} cal=[${tableModel?.report ?: "none"}] e=${"%.3f".format(Physics.eN)}/${Physics.sampleCount} ex=${"%.3f".format(Physics.eX)}/${Physics.sampleCountX} ey=${"%.3f".format(Physics.eY)}/${Physics.sampleCountY} route=${scene.routeMode} err=${Diag.lastError.ifEmpty { "none" }}"
    val ts = System.currentTimeMillis()
    ioExecutor.execute {
      val bmps = ArrayList<Bitmap>()
      try {
        val full = Bitmap.createBitmap(rs / ps, bh, Bitmap.Config.ARGB_8888)
        bmps.add(full)
        full.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(src))
        val rawBmp = Bitmap.createBitmap(full, 0, 0, bw, bh); bmps.add(rawBmp)
        val dbg = rawBmp.copy(Bitmap.Config.ARGB_8888, true); bmps.add(dbg)
        val cv = Canvas(dbg)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 26f; color = Color.WHITE; setShadowLayer(4f, 0f, 0f, Color.BLACK) }
        if (cal != null) { p.color = Color.CYAN; cv.drawRect(cal.l, cal.t, cal.r, cal.b, p) }
        p.color = Color.GREEN
        for ((px, py) in pk) cv.drawCircle(px, py, Math.max(r, 10f) * 1.2f, p)
        for (b in tr) {
          p.color = when (b.type) { Analyzer.T_SOLID -> Color.rgb(80, 160, 255); Analyzer.T_STRIPE -> Color.rgb(255, 170, 40); Analyzer.T_EIGHT -> Color.MAGENTA; Analyzer.T_CUE -> Color.WHITE; else -> Color.YELLOW }
          cv.drawCircle(b.x, b.y, r * 1.1f, p)
          val lab = when (b.type) { Analyzer.T_SOLID -> "S"; Analyzer.T_STRIPE -> "T"; Analyzer.T_EIGHT -> "8"; Analyzer.T_CUE -> "C"; else -> "?" }
          cv.drawText(lab, b.x - 8f, b.y - r * 1.4f, tp)
        }
        if (aim != null && aim.size >= 4) {
          p.color = Color.CYAN; var i = 0
          while (i + 3 < aim.size) { cv.drawLine(aim[i], aim[i + 1], aim[i + 2], aim[i + 3], p); i += 2 }
        }
        if (ghost != null && !ghost.first.isNaN()) { p.color = Color.CYAN; cv.drawCircle(ghost.first, ghost.second, r, p) }
        if (sel != null) {
          p.color = Color.GREEN; cv.drawLine(sel.tx, sel.ty, sel.px, sel.py, p)
          p.color = Color.WHITE; cv.drawCircle(sel.gx, sel.gy, sel.r, p)
        }
        cv.drawText(info, 20f, bh - 20f, tp)
        val ok1 = savePng(rawBmp, "bil_${ts}_raw.png"); val ok2 = savePng(dbg, "bil_${ts}_dbg.png")
        h.post { Toast.makeText(this, if (ok1 && ok2) "📸 حُفظت لقطتان في المعرض: Pictures/8BallAssist" else "تعذّر حفظ اللقطة", Toast.LENGTH_LONG).show() }
      } catch (e: Exception) {
        Diag.e("captureDebug", e)
        h.post { Toast.makeText(this, "تعذّر حفظ اللقطة", Toast.LENGTH_LONG).show() }
      } catch (e: OutOfMemoryError) {
        Diag.e("captureDebug", e)
        h.post { Toast.makeText(this, "الذاكرة لا تكفي لحفظ اللقطة", Toast.LENGTH_LONG).show() }
      } finally {
        // تحرير ذاكرة الصور الكبيرة فوراً (recycle آمن إن تكرر على الكائن نفسه)
        bmps.forEach { it.recycle() }
      }
    }
  }

  private fun savePng(bmp: Bitmap, name: String): Boolean {
    return try {
      if (Build.VERSION.SDK_INT >= 29) {
        val v = ContentValues().apply {
          put(MediaStore.Images.Media.DISPLAY_NAME, name); put(MediaStore.Images.Media.MIME_TYPE, "image/png")
          put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/8BallAssist")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return false
        contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        true
      } else {
        val dir = File(getExternalFilesDir(null), "debug"); dir.mkdirs()
        FileOutputStream(File(dir, name)).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        true
      }
    } catch (e: Exception) { Diag.e("savePng", e); false }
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
    showTable = true; resetScene(); lastAnalysis = 0L; calLock.reset(); rSamples.clear(); rLocked = 0f; tableModel = null
    bubble.update()
  }

  // تلقائية افتراضياً؛ 🎯 يبدأ معايرة يدوية، وضغطه ثانية (والمعايرة اليدوية فعّالة) يعيد التلقائية
  private fun toggleCalib() {
    if (prefs.calibStr != null) {
      prefs.calibStr = null
      Toast.makeText(this, if (prefs.autoCal) "عادت المعايرة التلقائية" else "عادت المعايرة الثابتة", Toast.LENGTH_SHORT).show()
      showTable = true; resetScene(); lastAnalysis = 0L; calLock.reset(); rSamples.clear(); rLocked = 0f; tableModel = null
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
    analysisExecutor.shutdownNow(); ioExecutor.shutdown()
    raws.fill(null); smalls.fill(null); last = null; prevSmall = null; rawCur = -1; smallCur = -1
    calibView?.let { runCatching { wm.removeView(it) } }
    fixView?.let { runCatching { wm.removeView(it) } }
    pickView?.let { runCatching { wm.removeView(it) } }
    if (::bubble.isInitialized) bubble.hide()
    if (::panel.isInitialized) panel.hide()
    if (::view.isInitialized) runCatching { wm.removeView(view) }
    vd?.release(); reader?.close(); proj?.stop()
    super.onDestroy()
  }
}
