package com.r9meter.ui

import android.content.Context
import android.content.SharedPreferences
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.sqrt

object Col {
    const val BG = 0xFF0E1014.toInt()
    const val PANEL = 0xFF161920.toInt()
    const val GRID = 0xFF262B34.toInt()
    const val TICK = 0xFF59616E.toInt()
    const val TEXT = 0xFFE8EAED.toInt()
    const val DIM = 0xFF8A919C.toInt()
    const val RED = 0xFFFF5252.toInt()
    const val YELLOW = 0xFFFFD54F.toInt()
    const val GREEN = 0xFF3DDC84.toInt()
    const val MOMENTARY = 0xFF4FC3F7.toInt()
    const val SHORT = 0xFFFFB74D.toInt()
    const val INTEGRATED = 0xFFECEFF1.toInt()
    const val ACCENT = 0xFF7C9CFF.toInt()
}

/** 화면 표시 전용 설정 (R9 앱에만 저장). 계산에 영향을 주는 설정은 플러그인에 있음. */
object Prefs {
    private lateinit var sp: SharedPreferences
    fun init(ctx: Context) { sp = ctx.getSharedPreferences("display", Context.MODE_PRIVATE) }

    private fun int(key: String, def: Int) = sp.getInt(key, def)
    private fun setInt(key: String, v: Int) = sp.edit().putInt(key, v).apply()
    private fun bool(key: String, def: Boolean) = sp.getBoolean(key, def)
    private fun setBool(key: String, v: Boolean) = sp.edit().putBoolean(key, v).apply()

    // Loudness: Range 0=dB(linear) 1=dB(non-linear) 2=BS1771 3=EBU+9 4=EBU+18, Scale 0=Absolute 1=Relative
    var loudRange: Int get() = int("loudRange", 3); set(v) = setInt("loudRange", v)
    var loudScale: Int get() = int("loudScale", 0); set(v) = setInt("loudScale", v)

    // History
    var showI: Boolean get() = bool("showI", true); set(v) = setBool("showI", v)
    var showS: Boolean get() = bool("showS", true); set(v) = setBool("showS", v)
    var showM: Boolean get() = bool("showM", true); set(v) = setBool("showM", v)

    // Levels: type 0=Peak+RMS 1=K-System; PR scale 0=dB(linear) 1=dB(non-linear); K 0=K-12 1=K-14 2=K-20
    var levelType: Int get() = int("levelType", 0); set(v) = setInt("levelType", v)
    var levelScale: Int get() = int("levelScale", 0); set(v) = setInt("levelScale", v)
    var kScale: Int get() = int("kScale", 2); set(v) = setInt("kScale", v)
    var showPeakHold: Boolean get() = bool("showPeakHold", true); set(v) = setBool("showPeakHold", v)
    var peakHoldIdx: Int get() = int("peakHoldIdx", 3); set(v) = setInt("peakHoldIdx", v)
    var readout: Int get() = int("readout", 0); set(v) = setInt("readout", v) // 0=Peak hold 1=Peak 2=RMS
    var levelColor: Int get() = int("levelColor", 0); set(v) = setInt("levelColor", v)

    val peakHoldNames = arrayOf("5 ms", "250 ms", "500 ms", "1000 ms", "5000 ms", "Infinite")
    val peakHoldMs = longArrayOf(5, 250, 500, 1000, 5000, Long.MAX_VALUE)
}

object Fmt {
    fun lufs(v: Float): String = if (v.isNaN() || v.isInfinite()) "-∞" else String.format(Locale.US, "%.1f", v)
    fun signed(v: Float): String = if (v.isNaN() || v.isInfinite()) "-∞" else String.format(Locale.US, "%+.1f", v)
    fun db(lin: Float): Float = if (lin > 0f) 20f * log10(lin) else Float.NEGATIVE_INFINITY
    fun time(sec: Double): String {
        val t = sec.toLong()
        return String.format(Locale.US, "%d:%02d:%02d", t / 3600, (t / 60) % 60, t % 60)
    }
}

object Paints {
    val bold: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    val regular: Typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL)

    fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
    fun stroke(color: Int, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; style = Paint.Style.STROKE; strokeWidth = w
    }
    fun dashed(color: Int, w: Float) = stroke(color, w).apply { pathEffect = DashPathEffect(floatArrayOf(w * 3, w * 3), 0f) }
    fun text(color: Int, size: Float, bold: Boolean = false, align: Paint.Align = Paint.Align.LEFT) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color; textSize = size; textAlign = align
            typeface = if (bold) Paints.bold else Paints.regular
            fontFeatureSettings = "tnum"
        }
}

/** Loudness 미터 눈금 (Insight 매뉴얼의 Range / Scale 옵션) */
class LoudScale(val range: Int, val relative: Boolean, val target: Float) {
    val lo: Float
    val hi: Float
    private val nonLinear = range == 1

    init {
        when (range) {
            2 -> if (relative) { lo = target - 21f; hi = target + 9f } else { lo = -45f; hi = -14f }   // BS1771
            3 -> if (relative) { lo = target - 18f; hi = target + 9f } else { lo = -41f; hi = -14f }   // EBU +9
            4 -> if (relative) { lo = target - 36f; hi = target + 18f } else { lo = -59f; hi = -5f }   // EBU +18
            else -> { lo = -60f; hi = 0f }                                                             // dB linear / non-linear
        }
    }

    /** 절대 LUFS → 0(아래)..1(위) */
    fun frac(v: Float): Float {
        if (v.isNaN() || v == Float.NEGATIVE_INFINITY) return 0f
        val f = ((v - lo) / (hi - lo)).coerceIn(0f, 1f)
        return if (nonLinear) 1f - sqrt(1f - f) else f // 위쪽(큰 값) 구간을 넓게
    }

    /** 눈금: (절대값, 라벨) */
    fun ticks(): List<Pair<Float, String>> {
        val span = hi - lo
        val step = when { span <= 32f -> 3f; span <= 60f -> 6f; else -> 10f }
        val out = ArrayList<Pair<Float, String>>()
        if (relative) {
            var r = ceil((lo - target) / step) * step
            while (r <= hi - target + 1e-3f) {
                out.add((target + r) to (if (abs(r) < 1e-3f) "0" else String.format(Locale.US, "%+.0f", r)))
                r += step
            }
        } else {
            var a = ceil(lo / step) * step
            while (a <= hi + 1e-3f) { out.add(a to String.format(Locale.US, "%.0f", a)); a += step }
        }
        return out
    }

    /** 수치 표시 (Relative이면 타깃 대비 LU) */
    fun label(v: Float): String = if (relative) Fmt.signed(v - target) else Fmt.lufs(v)
}

/** Levels 미터 눈금 */
class LevelScale(val type: Int, val prScale: Int, val k: Int) {
    val lo = -60f
    val hi = 0f
    val kRef: Float = when (k) { 0 -> 12f; 1 -> 14f; else -> 20f }

    fun frac(db: Float): Float {
        if (db.isNaN() || db == Float.NEGATIVE_INFINITY) return 0f
        val f = ((db - lo) / (hi - lo)).coerceIn(0f, 1f)
        return if (type == 0 && prScale == 1) 1f - sqrt(1f - f) else f
    }

    fun ticks(): List<Pair<Float, String>> {
        val out = ArrayList<Pair<Float, String>>()
        if (type == 1) {
            // K-System: 0 = -K dBFS
            var r = kRef
            while (r >= -kRef - 20f) {
                out.add((r - kRef) to (if (r == 0f) "0" else String.format(Locale.US, "%+.0f", r)))
                r -= if (r > -8f) 4f else 10f
            }
        } else {
            var d = 0f
            while (d >= lo) { out.add(d to String.format(Locale.US, "%.0f", d)); d -= 6f }
        }
        return out
    }

    /** dBFS → 막대 색 */
    fun colorFor(db: Float, scheme: Int): Int {
        if (type == 1) {
            val rel = db + kRef
            return when { rel > 4f -> Col.RED; rel > 0f -> Col.YELLOW; else -> Col.GREEN }
        }
        return when (scheme) {
            1 -> when { db > -1f -> Col.RED; db > -9f -> 0xFF64B5F6.toInt(); else -> 0xFF1E88E5.toInt() }
            2 -> when { db > -1f -> Col.RED; else -> 0xFFCFD8DC.toInt() }
            else -> when { db > -1f -> Col.RED; db > -9f -> Col.YELLOW; else -> Col.GREEN }
        }
    }
}

fun Float.isValid() = !isNaN() && this != Float.NEGATIVE_INFINITY
fun floorTo(v: Float, step: Float) = floor(v / step) * step
