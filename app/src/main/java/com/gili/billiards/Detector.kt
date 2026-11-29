package com.gili.billiards
import android.content.Context
import com.google.ai.edge.litert.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

// كرة مكتشفة بالنموذج (بكسلات الشاشة الحقيقية). cls: 0 بيضاء، 1 مصمتة، 2 مخططة، 3 سوداء
class Det(val x: Float, val y: Float, val r: Float, val cls: Int, val conf: Float)

// يشغّل assets/best.tflite (YOLOv8n، مدخل 1×3×960×960، مخرج 1×8×18900: 4 للمربع + 4 فئات)
class Detector(ctx: Context) {
  private val N = 960
  private val A = 18900
  private var interp: Interpreter? = null
  private val inBuf = ByteBuffer.allocateDirect(3 * N * N * 4).order(ByteOrder.nativeOrder())
  private val out = Array(1) { Array(8) { FloatArray(A) } }

  init {
    try {
      val bytes = ctx.assets.open("best.tflite").use { it.readBytes() }
      val bb = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
      bb.put(bytes); bb.rewind()
      val ip = Interpreter(bb, Interpreter.Options().setNumThreads(4))
      val ish = ip.getInputTensor(0).shape(); val osh = ip.getOutputTensor(0).shape()
      interp = if (ish.contentEquals(intArrayOf(1, 3, N, N)) && osh.contentEquals(intArrayOf(1, 8, A))) ip else null
    } catch (e: Throwable) { interp = null }
  }

  val ok: Boolean get() = interp != null

  // يرجع null إن لم يتوفر النموذج (فيستعمل المحلل الطريقة القديمة)
  fun detect(f: Full): List<Det>? {
    val ip = interp ?: return null
    val sc = N.toFloat() / max(f.w, f.h)
    val nw = (f.w * sc).roundToInt().coerceAtMost(N); val nh = (f.h * sc).roundToInt().coerceAtMost(N)
    val padX = (N - nw) / 2; val padY = (N - nh) / 2
    val plane = N * N
    val arr = FloatArray(3 * plane) { 114f / 255f }   // letterbox رمادي مثل التدريب
    val offs = floatArrayOf(-0.8f, 0f, 0.8f)
    for (y in 0 until nh) {
      val sy = (y + 0.5f) / sc
      for (x in 0 until nw) {
        val sx = (x + 0.5f) / sc
        var r = 0; var g = 0; var b = 0
        for (oy in offs) for (ox in offs) {
          val c = f.px((sx + ox).roundToInt(), (sy + oy).roundToInt())
          r += (c shr 16) and 255; g += (c shr 8) and 255; b += c and 255
        }
        val o = (padY + y) * N + padX + x
        arr[o] = r / 2295f; arr[plane + o] = g / 2295f; arr[2 * plane + o] = b / 2295f   // 9×255
      }
    }
    inBuf.rewind(); inBuf.asFloatBuffer().put(arr); inBuf.rewind()
    ip.run(inBuf, out)
    val o = out[0]
    // الإحداثيات إما مطبّعة 0..1 أو ببكسلات 960
    var maxW = 0f
    for (i in 0 until A) if (o[2][i] > maxW) maxW = o[2][i]
    val k = if (maxW <= 2f) N.toFloat() else 1f
    val cand = ArrayList<Det>()
    for (i in 0 until A) {
      var bc = 0; var bs = o[4][i]
      for (c in 1..3) if (o[4 + c][i] > bs) { bs = o[4 + c][i]; bc = c }
      if (bs < 0.35f) continue
      val x = (o[0][i] * k - padX) / sc; val y = (o[1][i] * k - padY) / sc
      val r = (o[2][i] + o[3][i]) * k / 4f / sc
      if (r < 4f) continue
      cand.add(Det(x, y, r, bc, bs))
    }
    cand.sortByDescending { it.conf }
    val keep = ArrayList<Det>()
    for (c in cand) if (keep.none { hypot(c.x - it.x, c.y - it.y) < 0.9f * min(c.r, it.r) }) keep.add(c)
    return keep
  }
}
