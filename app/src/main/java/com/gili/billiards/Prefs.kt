package com.gili.billiards
import android.content.Context
import kotlin.math.abs

// إعدادات محفوظة بين التشغيلات
class Prefs(c: Context) {
  private val sp = c.getSharedPreferences("p", Context.MODE_PRIVATE)
  var single: Boolean
    get() = sp.getBoolean("single", false)
    set(v) { sp.edit().putBoolean("single", v).apply() }
  var haptic: Boolean
    get() = sp.getBoolean("haptic", true)
    set(v) { sp.edit().putBoolean("haptic", v).apply() }
  // سماكة الخطوط: 0 رفيع، 1 متوسط، 2 سميك
  var thick: Int
    get() = sp.getInt("thick", 1).coerceIn(0, 2)
    set(v) { sp.edit().putInt("thick", v).apply() }
  // مكان الزر العائم (-1 = لم يُحفظ بعد)
  var bx: Int
    get() = sp.getInt("bx", -1)
    set(v) { sp.edit().putInt("bx", v).apply() }
  var by: Int
    get() = sp.getInt("by", -1)
    set(v) { sp.edit().putInt("by", v).apply() }
  // مجموعتك: 0 الكل، 1 مصمتة، 2 مخططة
  var group: Int
    get() = sp.getInt("group", 0).coerceIn(0, 2)
    set(v) { sp.edit().putInt("group", v).apply() }
  // حفظ لقطات + تصنيفات تلقائية لتدريب نموذج ذكاء صناعي
  var collect: Boolean
    get() = sp.getBoolean("collect", false)
    set(v) { sp.edit().putBoolean("collect", v).apply() }
  // استخدام نموذج الذكاء الصناعي (best.tflite) لاكتشاف الكرات وتصنيفها
  var useModel: Boolean
    get() = sp.getBoolean("useModel", true)
    set(v) { sp.edit().putBoolean("useModel", v).apply() }
  var calibStr: String?
    get() = sp.getString("calib", null)
    set(v) { sp.edit().putString("calib", v).apply() }
  // المعايرة صالحة فقط إن طابقت أبعاد الشاشة الحالية
  fun calib(w: Int, h: Int): Calib? {
    val c = Calib.decode(calibStr) ?: return null
    return if (abs(c.w - w) <= 2 && abs(c.h - h) <= 2) c else null
  }
}
