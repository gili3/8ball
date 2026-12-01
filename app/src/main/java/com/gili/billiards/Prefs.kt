package com.gili.billiards
import android.content.Context
import kotlin.math.abs

// إعدادات محفوظة بين التشغيلات
class Prefs(c: Context) {
  private val sp = c.getSharedPreferences("p", Context.MODE_PRIVATE)
  // مكان الزر العائم (-1 = لم يُحفظ بعد)
  var bx: Int
    get() = sp.getInt("bx", -1)
    set(v) { sp.edit().putInt("bx", v).apply() }
  var by: Int
    get() = sp.getInt("by", -1)
    set(v) { sp.edit().putInt("by", v).apply() }
  // مكان الشريط السفلي (-1 = الافتراضي: أسفل الشاشة في الوسط)
  var barX: Int
    get() = sp.getInt("barx", -1)
    set(v) { sp.edit().putInt("barx", v).apply() }
  var barY: Int
    get() = sp.getInt("bary", -1)
    set(v) { sp.edit().putInt("bary", v).apply() }
  // مجموعتك (يدوي): 0 الكل، 1 مصمتة، 2 مخططة، 3 السوداء فقط
  var group: Int
    get() = sp.getInt("group", 0).coerceIn(0, 3)
    set(v) { sp.edit().putInt("group", v).apply() }
  // نافذة التصويب: مكانها، طيّها، وإظهارها
  var px: Int
    get() = sp.getInt("px", -1)
    set(v) { sp.edit().putInt("px", v).apply() }
  var py: Int
    get() = sp.getInt("py", -1)
    set(v) { sp.edit().putInt("py", v).apply() }
  var panelCollapsed: Boolean
    get() = sp.getBoolean("pc", false)
    set(v) { sp.edit().putBoolean("pc", v).apply() }
  var panelOn: Boolean
    get() = sp.getBoolean("pon", false)
    set(v) { sp.edit().putBoolean("pon", v).apply() }
  // وضع المعايرة غير اليدوية: false = ثابتة (الافتراضي)، true = تلقائية من الصورة
  var autoCal: Boolean
    get() = sp.getBoolean("autocal", true)
    set(v) { sp.edit().putBoolean("autocal", v).apply() }
  // تحليل دورك فقط (يُقرأ من الإطار الأخضر حول صورتك)
  var turnOnly: Boolean
    get() = sp.getBoolean("turnonly", true)
    set(v) { sp.edit().putBoolean("turnonly", v).apply() }
  // معامل ارتداد الجدار المقيس من تجارب اللعبة (1 = مثالي)
  var eN: Float
    get() = sp.getFloat("en", 1f).coerceIn(Physics.E_MIN, Physics.E_MAX)
    set(v) { sp.edit().putFloat("en", v).apply() }
  // معامل ارتداد كل محور على حدة (جدران عمودية x / أفقية y)؛ 0 = لم يُتعلَّم بعد
  var eX: Float
    get() = sp.getFloat("enx", 0f)
    set(v) { sp.edit().putFloat("enx", v).apply() }
  var eY: Float
    get() = sp.getFloat("eny", 0f)
    set(v) { sp.edit().putFloat("eny", v).apply() }
  // سرعة العصا (م/ث) عند قوة 100%: عايِرها حسب عصاك (3 إلى 8)
  var speedAt100: Float
    get() = sp.getFloat("spd100", 5f).coerceIn(3f, 8f)
    set(v) { sp.edit().putFloat("spd100", v).apply() }
  // جمع بيانات الضربات محلياً للتدريب (مُعطَّل افتراضياً)
  var collect: Boolean
    get() = sp.getBoolean("collect", false)
    set(v) { sp.edit().putBoolean("collect", v).apply() }
  var calibStr: String?
    get() = sp.getString("calib", null)
    set(v) { sp.edit().putString("calib", v).apply() }
  // المعايرة صالحة فقط إن طابقت أبعاد الشاشة الحالية
  fun calib(w: Int, h: Int): Calib? {
    val c = Calib.decode(calibStr)
    if (c != null && abs(c.w - w) <= 2 && abs(c.h - h) <= 2) return c
    return if (autoCal) null else Calib.preset(w, h)   // يدوية > (ثابتة أو تلقائية حسب الاختيار)
  }
}
