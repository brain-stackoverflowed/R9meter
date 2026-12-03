package com.r9meter.ui

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.log10

/** 현재 테마 색 (Themes.apply가 채움). 기본값 = Insight 테마 */
object Col {
    @JvmField var BG = 0xFF111214.toInt()
    @JvmField var PANEL = 0xFF16181B.toInt()
    @JvmField var PANEL_BORDER = 0xFF2A2C30.toInt()
    @JvmField var TROUGH = 0xFF23262A.toInt()
    @JvmField var GRID = 0xFF2C2F33.toInt()
    @JvmField var GUIDE = 0xFF33363B.toInt()
    @JvmField var TICK = 0xFF8A8D92.toInt()
    @JvmField var TEXT = 0xFFEAEAEA.toInt()
    @JvmField var DIM = 0xFF8E9196.toInt()
    @JvmField var BUTTON = 0xFF2A2C30.toInt()
    @JvmField var ACCENT = 0xFF3CC274.toInt()
    @JvmField var RED = 0xFFFF4D6A.toInt()
    @JvmField var YELLOW = 0xFFF5D10C.toInt()
    @JvmField var GREEN = 0xFF3CC274.toInt()
    @JvmField var LEVEL = 0xFFBDBFC2.toInt()
    @JvmField var LINE = 0xFFEAEAEA.toInt()
    @JvmField var TROUGH_YELLOW = 0xFF26241A.toInt()
    @JvmField var TROUGH_RED = 0xFF281C20.toInt()
    @JvmField var HIST_M = 0xFF6E7176.toInt()
    @JvmField var HIST_S = 0xFFEAEAEA.toInt()
    @JvmField var HIST_I = 0xFF3CC274.toInt()
    @JvmField var PLOT = 0xFF131417.toInt()
    @JvmField var FILL = 0xFF2B2E33.toInt()
}

/** 화면 표시 전용 설정 (R9 앱에만 저장). 계산에 영향을 주는 설정은 플러그인에 있음. */
object Prefs {
    private lateinit var sp: SharedPreferences
    fun init(ctx: Context) { sp = ctx.getSharedPreferences("display", Context.MODE_PRIVATE) }

    private fun int(key: String, def: Int) = sp.getInt(key, def)
    private fun setInt(key: String, v: Int) { sp.edit().putInt(key, v).apply(); version++ }
    private fun bool(key: String, def: Boolean) = sp.getBoolean(key, def)
    private fun setBool(key: String, v: Boolean) { sp.edit().putBoolean(key, v).apply(); version++ }
    private fun float(key: String, def: Float) = sp.getFloat(key, def)
    private fun setFloat(key: String, v: Float) { sp.edit().putFloat(key, v).apply(); version++ }

    /** 설정이 바뀔 때마다 증가 → 뷰가 다시 그림 */
    @Volatile var version = 0
        private set

    // Loudness (Insight: Range / Scale)
    var loudRange: Int get() = int("loudRange2", 1); set(v) = setInt("loudRange2", v)   // DbScale 번호
    var loudScale: Int get() = int("loudScale", 0); set(v) = setInt("loudScale", v)      // 0 Absolute 1 Relative

    // History
    var showI: Boolean get() = bool("showI", true); set(v) = setBool("showI", v)
    var showS: Boolean get() = bool("showS", true); set(v) = setBool("showS", v)
    var showM: Boolean get() = bool("showM", true); set(v) = setBool("showM", v)

    // Levels (Insight: Meter display type / Scale / Peak hold / Integration / Readout / Color)
    var levelType: Int get() = int("levelType", 0); set(v) = setInt("levelType", v)      // 0 Peak+RMS 1 K-System
    var levelScale: Int get() = int("levelScale2", 1); set(v) = setInt("levelScale2", v) // DbScale 번호
    var kScale: Int get() = int("kScale", 2); set(v) = setInt("kScale", v)               // 0 K-12 1 K-14 2 K-20
    var showPeakHold: Boolean get() = bool("showPeakHold", true); set(v) = setBool("showPeakHold", v)
    var peakHoldIdx: Int get() = int("peakHoldIdx", 3); set(v) = setInt("peakHoldIdx", v)
    var readout: Int get() = int("readout2", 0); set(v) = setInt("readout2", v)          // 0 Max Peak 1 Peak Hold 2 Peak
    var levelColor: Int get() = int("levelColor2", 0); set(v) = setInt("levelColor2", v) // 0 Grayscale 1 Green 2 Blue

    // Spectrum (표시)
    var specShowPeak: Boolean get() = bool("specShowPeak2", false); set(v) = setBool("specShowPeak2", v)
    var specPeakIdx: Int get() = int("specPeakIdx2", 2); set(v) = setInt("specPeakIdx2", v)
    var specRange: Int get() = int("specRange2", 2); set(v) = setInt("specRange2", v)    // 0 60 1 90 2 120 dB
    var specSmooth: Int get() = int("specSmooth", 2); set(v) = setInt("specSmooth", v)   // 0 없음 1 1/12 2 1/6 3 1/3 옥타브
    /** 에너지 집중 표시: 0 끔 1 약하게(+9 dB) 2 보통(+6 dB) 3 강하게(+4 dB) */
    var specEnergyLevel: Int get() = int("specEnergyLevel", 1); set(v) = setInt("specEnergyLevel", v)
    /** 기준 기울기: 0 −3 dB/oct (핑크) 1 −4.5 dB/oct (일반 믹스) 2 −6 dB/oct */
    var specTilt: Int get() = int("specTilt", 1); set(v) = setInt("specTilt", v)
    /** 평균 시간: 0 1초 1 3초 2 10초 */
    var specEnergySec: Int get() = int("specEnergySec", 1); set(v) = setInt("specEnergySec", v)
    var specEnergyRef: Boolean get() = bool("specEnergyRef", false); set(v) = setBool("specEnergyRef", v)
    var specWaterfall: Boolean get() = bool("specWaterfall", true); set(v) = setBool("specWaterfall", v)

    // Spectrogram (표시)
    var sgMode: Int get() = int("sgMode2", 0); set(v) = setInt("sgMode2", v)       // 0 2D 1 3D
    var sgColor: Int get() = int("sgColor2", 0); set(v) = setInt("sgColor2", v)    // 0 Grayscale 1 Hot 2 Ice
    var sgSpeed: Int get() = int("sgSpeed2", 0); set(v) = setInt("sgSpeed2", v)    // 0 Max Info 1 Fast 2 Medium 3 Slow
    var sgOrient: Int get() = int("sgOrient", 0); set(v) = setInt("sgOrient", v)   // 0 주파수 가로(시간 ↓) 1 주파수 세로(시간 →)
    var sgCamera: Int get() = int("sgCamera2", 2); set(v) = setInt("sgCamera2", v) // 0 Front High 1 Front Low 2 Diagonal 3 Side Low 4 Side High
    var sgZoom: Float get() = float("sgZoom", 2.4f); set(v) = setFloat("sgZoom", v)
    var sgHeight: Float get() = float("sgHeight", 0.333f); set(v) = setFloat("sgHeight", v)
    var sgHistory: Float get() = float("sgHistory", 8f); set(v) = setFloat("sgHistory", v)
    var sgLod: Int get() = int("sgLod", 1); set(v) = setInt("sgLod", v)            // 0 Low 1 Medium 2 High
    var sgFloor: Int get() = int("sgFloor", 1); set(v) = setInt("sgFloor", v)      // 0 −80 1 −100 2 −120 dB

    // Sound Field (표시)
    var sfMode: Int get() = int("sfMode", 0); set(v) = setInt("sfMode", v)       // 0 Polar Sample 1 Polar Level 2 Lissajous

    // 테마
    var theme: String get() = sp.getString("theme", "Insight") ?: "Insight"; set(v) { sp.edit().putString("theme", v).apply(); version++ }
    /** PC 플러그인에서 받은 사용자 테마 (JSON 배열) */
    var customThemes: String get() = sp.getString("customThemes", "[]") ?: "[]"; set(v) { sp.edit().putString("customThemes", v).apply() }

    // 성능
    var fps60: Boolean get() = bool("fps60", false); set(v) = setBool("fps60", v)
    var lowLatencyWifi: Boolean get() = bool("lowLatencyWifi", false); set(v) = setBool("lowLatencyWifi", v)

    // 레이아웃
    var layoutsJson: String get() = sp.getString("layoutsJson", "") ?: ""; set(v) { sp.edit().putString("layoutsJson", v).apply() }
    /** 기능 선택 화면에서 고른 조합 (패널 ID 콤마 구분). 비어 있으면 PC 프리셋 사용 */
    var combo: String get() = sp.getString("combo", "") ?: ""; set(v) { sp.edit().putString("combo", v).apply() }

    val peakHoldNames = arrayOf("5", "250", "500", "1000", "5000", "Infinite")
    val peakHoldMs = longArrayOf(5, 250, 500, 1000, 5000, Long.MAX_VALUE)
}

object Fmt {
    fun lufs(v: Float): String = if (v.isNaN() || v.isInfinite()) "−Inf" else String.format(Locale.US, "%.1f", v).replace('-', '−')
    fun signed(v: Float): String = if (v.isNaN() || v.isInfinite()) "−Inf" else String.format(Locale.US, "%+.1f", v).replace('-', '−')
    fun db(lin: Float): Float = if (lin > 0f) 20f * log10(lin) else Float.NEGATIVE_INFINITY
    fun time(sec: Double): String {
        val t = sec.toLong()
        return if (t < 3600) String.format(Locale.US, "%d:%02d", t / 60, t % 60)
        else String.format(Locale.US, "%d:%02d:%02d", t / 3600, (t / 60) % 60, t % 60)
    }
    fun freq(f: Float): String = when {
        f >= 1000f -> { val k = f / 1000f; if (abs(k - Math.round(k)) < 0.05f) "${Math.round(k)}k" else String.format(Locale.US, "%.1fk", k) }
        else -> Math.round(f).toString()
    }
    fun neg(v: Int) = if (v == 0) "0" else if (v < 0) "−${-v}" else "$v"
}

/** 같은 값이면 문자열을 다시 만들지 않음 (그리기 중 메모리 할당 → GC 끊김 방지) */
class CachedText(private val format: (Float) -> String) {
    private var lastKey = Int.MIN_VALUE
    private var lastText = ""
    fun get(v: Float): String {
        val key = if (v.isNaN() || v.isInfinite()) Int.MIN_VALUE + 1 else Math.round(v * 10f)
        if (key != lastKey) { lastKey = key; lastText = format(v) }
        return lastText
    }
}

/** 10Hz로 오는 값을 화면 프레임마다 부드럽게 이어줌 */
class Smoother(private val tauSec: Float = 0.07f) {
    var value = Float.NaN
        private set
    fun step(target: Float, dt: Float): Boolean {
        if (target.isNaN() || target.isInfinite()) { val moving = !value.isNaN(); value = target; return moving }
        if (value.isNaN() || value.isInfinite()) { value = target; return true }
        val a = 1f - exp(-dt / tauSec)
        val d = target - value
        if (abs(d) < 0.02f) { value = target; return false }
        value += d * a
        return true
    }
}

/** 주어진 폭에 맞게 글자 크기를 줄임 (최대 maxSize) */
fun Paint.fitTextSize(sample: String, width: Float, maxSize: Float, minSize: Float = 8f) {
    textSize = maxSize
    val w = measureText(sample)
    if (w > width && w > 0f) textSize = maxOf(minSize, maxSize * width / w)
}

object Paints {
    val bold: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val light: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    val regular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)

    fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
    fun stroke(color: Int, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; style = Paint.Style.STROKE; strokeWidth = w; strokeJoin = Paint.Join.ROUND
    }
    fun dashed(color: Int, w: Float) = stroke(color, w).apply { pathEffect = DashPathEffect(floatArrayOf(w * 3, w * 3), 0f) }
    fun text(color: Int, size: Float, face: Typeface = regular, align: Paint.Align = Paint.Align.LEFT) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color; textSize = size; textAlign = align; typeface = face
            fontFeatureSettings = "tnum"
        }
}

/**
 * dB 눈금 (Insight Loudness·Levels 공통 Scale 옵션)
 *  0 dB (linear)     : −60..0 균등
 *  1 dB (non-linear) : 0..−20 위쪽 45%, −20..−50 45%, −50..−Inf 10% (Insight와 같은 배치)
 *  2 BS1771 : −45..−14 (Relative −21..+9)
 *  3 EBU +9 : −41..−14 (Relative −18..+9)
 *  4 EBU +18: −59..−5  (Relative −36..+18)
 */
class DbScale(val kind: Int, val relative: Boolean = false, val target: Float = -23f, val loudness: Boolean = true) {
    val lo: Float
    val hi: Float
    val ticks: List<Pair<Float, String>>
    /** 가이드선 위치 (눈금보다 촘촘) */
    val guides: FloatArray

    init {
        when (kind) {
            2 -> if (relative) { lo = target - 21f; hi = target + 9f } else { lo = -45f; hi = -14f }
            3 -> if (relative) { lo = target - 18f; hi = target + 9f } else { lo = -41f; hi = -14f }
            4 -> if (relative) { lo = target - 36f; hi = target + 18f } else { lo = -59f; hi = -5f }
            else -> { lo = -60f; hi = 0f }
        }
        val t = ArrayList<Pair<Float, String>>()
        val g = ArrayList<Float>()
        when (kind) {
            1 -> {
                val marks = if (loudness) intArrayOf(0, -3, -6, -10, -15, -20, -30, -40, -50) else intArrayOf(0, -5, -10, -15, -20, -30, -40, -50)
                for (m in marks) t.add(m.toFloat() to label(m.toFloat()))
                t.add(-70f to "−Inf")
                var v = 0; while (v >= -20) { g.add(v.toFloat()); v -= 1 }   // 위쪽은 1 dB 가이드
                v = -22; while (v >= -50) { g.add(v.toFloat()); v -= 2 }
            }
            0 -> {
                var v = 0f; while (v >= -60f) { t.add(v to label(v)); v -= 6f }
                v = 0f; while (v >= -60f) { g.add(v); v -= 2f }
            }
            else -> {
                val span = hi - lo
                val step = if (span <= 32f) 3f else 6f
                var a = ceil(lo / step) * step
                while (a <= hi + 1e-3f) { t.add(a to label(a)); a += step }
                a = ceil(lo); while (a <= hi) { g.add(a); a += 1f }
            }
        }
        ticks = t
        guides = g.toFloatArray()
    }

    private fun label(v: Float): String =
        if (relative) { val r = Math.round(v - target); if (r == 0) "0" else String.format(Locale.US, "%+d", r).replace('-', '−') }
        else Fmt.neg(Math.round(v))

    /** dB → 0(아래)..1(위) */
    fun frac(v: Float): Float {
        if (v.isNaN() || v == Float.NEGATIVE_INFINITY) return 0f
        if (kind == 1) {
            return when {
                v >= 0f -> 1f
                v >= -20f -> 1f - (-v / 20f) * 0.45f
                v >= -50f -> 0.55f - ((-v - 20f) / 30f) * 0.45f
                v >= -70f -> 0.10f - ((-v - 50f) / 20f) * 0.10f
                else -> 0f
            }
        }
        return ((v - lo) / (hi - lo)).coerceIn(0f, 1f)
    }

    fun text(v: Float): String = if (relative) Fmt.signed(v - target) else Fmt.lufs(v)

    companion object {
        val names = listOf("dB (linear)", "dB (non-linear)", "BS.1771", "EBU +9", "EBU +18")
    }
}

/** K-System 눈금 (Levels) */
class KScale(val k: Int) {
    val kRef: Float = when (k) { 0 -> 12f; 1 -> 14f; else -> 20f }
    val ticks: List<Pair<Float, String>>
    init {
        val t = ArrayList<Pair<Float, String>>()
        var r = kRef
        while (r >= -kRef - 20f) {
            t.add((r - kRef) to (if (r == 0f) "0" else String.format(Locale.US, "%+.0f", r).replace('-', '−')))
            r -= if (r > -8f) 4f else 10f
        }
        ticks = t
    }
    fun frac(db: Float): Float = if (db.isNaN() || db == Float.NEGATIVE_INFINITY) 0f else ((db + 60f) / 60f).coerceIn(0f, 1f)
    fun color(db: Float): Int { val rel = db + kRef; return when { rel > 4f -> Col.RED; rel > 0f -> Col.YELLOW; else -> Col.GREEN } }
}

/** 손가락 위치 정보 말풍선 */
class Tooltip(private val d: Float) {
    private val bg = Paints.fill(0xF0202226.toInt())
    private val border = Paints.stroke(0xFF4A4D52.toInt(), 1f * d)
    val text = Paints.text(Col.TEXT, 12f * d, Paints.bold)
    private val r = RectF()
    fun draw(c: Canvas, x: Float, y: Float, s: String, w: Int, h: Int) {
        val tw = text.measureText(s) + 16f * d
        val th = text.textSize + 12f * d
        var bx = x - tw / 2
        var by = y - th - 14f * d
        if (by < 4f * d) by = y + 14f * d
        bx = bx.coerceIn(4f * d, w - tw - 4f * d)
        by = by.coerceIn(4f * d, h - th - 4f * d)
        r.set(bx, by, bx + tw, by + th)
        c.drawRoundRect(r, 6f * d, 6f * d, bg)
        c.drawRoundRect(r, 6f * d, 6f * d, border)
        c.drawText(s, bx + 8f * d, by + th / 2 + text.textSize * 0.35f, text)
    }
}

fun Float.isValid() = !isNaN() && this != Float.NEGATIVE_INFINITY
