package com.gili.billiards
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.util.Locale
import kotlin.math.*

// يسجّل بيانات التدريب محلياً (shots.jsonl داخل ملفات التطبيق): لكل ضربة حقيقية، حالة الطاولة قبلها (بالبوصة 100×50)،
// الضربات التي اقترحها التطبيق مع ميزاتها، أي اقتراح اتبعه اللاعب (من زاوية خط اللعبة)، وما حدث بعدها (الكرات الداخلة).
// لا يُرسَل شيء خارج الجهاز؛ التصدير يدوي من الشاشة الرئيسية. يعمل فقط إن فعّلتَ «جمع البيانات».
class ShotLog(private val ctx: Context) {
  private class Snap(val prefix: String, val ids: IntArray, val xs: FloatArray, val ys: FloatArray,
                     val cueId: Int, val cueX: Float, val cueY: Float, val at: Long)

  private var armed: Snap? = null
  private var pending: Snap? = null
  private val file: File get() = File(ctx.filesDir, "shots.jsonl")

  private fun n(v: Float) = String.format(Locale.US, "%.2f", v)
  private fun n4(v: Float) = String.format(Locale.US, "%.4f", v)

  fun count(): Int = try { if (file.exists()) file.useLines { it.count() } else 0 } catch (e: Exception) { Diag.e("ShotLog.count", e); 0 }
  fun clear() { try { file.delete() } catch (e: Exception) { Diag.e("ShotLog.clear", e) } }

  // يُستدعى مع كل تحليل: moving = كرات تتحرك الآن، settleAt = وقت السكون المتوقع
  fun update(sc: Scene, moving: Boolean, now: Long, settleAt: Long) {
    try {
      val p = pending
      if (p != null && now - p.at > 40000L) pending = null            // ضربة عالقة: نتجاهلها
      if (!sc.has()) return
      val q = pending
      if (moving) { if (q == null && armed != null) pending = armed; return }
      if (q != null) {
        if (now >= settleAt) { finish(sc, q); pending = null; armed = null }
        return
      }
      if (sc.shots.isNotEmpty() && !sc.frozen) armed = snapshot(sc, now)
    } catch (e: Exception) { Diag.e("ShotLog.update", e) }
  }

  private fun snapshot(sc: Scene, now: Long): Snap? {
    val cal = sc.cal ?: return null
    val cue = sc.cue() ?: return null
    val tm = TableMap(cal, sc.r)
    val others = sc.tracks.filter { it.confirmed && it.id != cue.id }
    val sb = StringBuilder()
    sb.append("{\"v\":1,\"ts\":").append(System.currentTimeMillis())
    sb.append(",\"grp\":").append(sc.group)
    sb.append(",\"r\":").append(n(tm.ballRadiusIn)).append(",\"h\":").append(n(tm.heightIn))
    sb.append(",\"cue\":[").append(n(tm.u(cue.x))).append(',').append(n(tm.v(cue.y))).append(']')
    sb.append(",\"balls\":[")
    for ((i, t) in others.withIndex()) {
      if (i > 0) sb.append(',')
      sb.append('[').append(t.id).append(',').append(n(tm.u(t.x))).append(',').append(n(tm.v(t.y))).append(',').append(t.type).append(']')
    }
    sb.append(']')
    val aim = if (sc.aimIsLive && !sc.aimAngle.isNaN()) sc.aimAngle else Float.NaN
    sb.append(",\"aim\":").append(if (aim.isNaN()) "null" else n4(aim))
    var chosen = -1; var best = 3.0
    sb.append(",\"shots\":[")
    for ((i, s) in sc.shots.withIndex()) {
      val ang = atan2((s.gy - cue.y).toDouble(), (s.gx - cue.x).toDouble())
      if (!aim.isNaN()) {
        val d = abs(Math.toDegrees(atan2(sin(aim - ang), cos(aim - ang))))
        if (d < best) { best = d; chosen = i }
      }
      if (i > 0) sb.append(',')
      sb.append("{\"t\":").append(s.key / 100).append(",\"p\":").append(s.pocketIdx).append(",\"wl\":").append(s.key % 10)
      sb.append(",\"cut\":").append(n(s.cut)).append(",\"pw\":").append(s.power).append(",\"scr\":").append(if (s.scratch) 1 else 0)
      sb.append(",\"f\":[")
      val f = ShotModel.features(tm, s)
      for (k in f.indices) { if (k > 0) sb.append(','); sb.append(String.format(Locale.US, "%.5f", f[k])) }
      sb.append("]}")
    }
    sb.append("],\"chosen\":").append(chosen)
    return Snap(sb.toString(), IntArray(others.size) { others[it].id }, FloatArray(others.size) { others[it].x },
      FloatArray(others.size) { others[it].y }, cue.id, cue.x, cue.y, now)
  }

  private fun finish(sc: Scene, p: Snap) {
    val cal = sc.cal ?: return
    if (file.exists() && file.length() > 20_000_000L) return         // سقف حجم الملف
    val tm = TableMap(cal, sc.r)
    val r = sc.r
    val potted = ArrayList<Int>()
    var movedAny = false
    for (k in p.ids.indices) {
      val t = sc.tracks.firstOrNull { it.id == p.ids[k] && it.confirmed }
      if (t == null) { potted.add(p.ids[k]); movedAny = true }
      else if (hypot(t.x - p.xs[k], t.y - p.ys[k]) > 1.5f * r) movedAny = true
    }
    val cue = sc.cue()
    val cueLost = cue == null || cue.id != p.cueId
    if (cue != null && hypot(cue.x - p.cueX, cue.y - p.cueY) > 2f * r) movedAny = true
    if (!movedAny) return                                             // ضجيج كشف لا ضربة حقيقية
    val sb = StringBuilder(p.prefix)
    sb.append(",\"out\":{\"potted\":[")
    for ((i, id) in potted.withIndex()) { if (i > 0) sb.append(','); sb.append(id) }
    sb.append("],\"cueLost\":").append(if (cueLost) "true" else "false")
    if (cue != null) sb.append(",\"cue\":[").append(n(tm.u(cue.x))).append(',').append(n(tm.v(cue.y))).append(']')
    sb.append("}}\n")
    file.appendText(sb.toString())
  }

  // نسخ البيانات إلى مجلد التنزيلات (Download/8BallAssist) ليُرفع إلى Colab للتدريب
  fun export(): Boolean {
    return try {
      val src = file
      if (!src.exists() || src.length() == 0L) return false
      val name = "8ball_shots_" + System.currentTimeMillis() + ".jsonl"
      if (Build.VERSION.SDK_INT >= 29) {
        val v = ContentValues().apply {
          put(MediaStore.Downloads.DISPLAY_NAME, name)
          put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
          put(MediaStore.Downloads.RELATIVE_PATH, "Download/8BallAssist")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return false
        ctx.contentResolver.openOutputStream(uri)?.use { o -> src.inputStream().use { it.copyTo(o) } }
      } else {
        val dir = File(ctx.getExternalFilesDir(null), "export"); dir.mkdirs()
        src.copyTo(File(dir, name), true)
      }
      true
    } catch (e: Exception) { Diag.e("ShotLog.export", e); false }
  }
}
