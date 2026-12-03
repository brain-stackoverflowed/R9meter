package com.r9meter.ui

import android.content.Context
import android.content.SharedPreferences
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sqrt

/** Insight 2 스타일 색 */
/** Insight 2 스타일 색 — 파란 기 없는 중립 회색 (R9 화면은 차갑게 보여서 파란 기가 도드라짐) */
object Col {
    const val BG = 0xFF111111.toInt()
    const val PANEL = 0xFF1A1A1A.toInt()
    const val PANEL_BORDER = 0xFF2A2A2A.toInt()
    const val TROUGH = 0xFF242424.toInt()
    const val GRID = 0xFF2E2E2E.toInt()
    const val TICK = 0xFF808080.toInt()
    const val TEXT = 0xFFEAEAEA.toInt()
    const val DIM = 0xFF8E8E8E.toInt()
    const val BUTTON = 0xFF2A2A2A.toInt()
    const val RED = 0xFFFF4D6A.toInt()
    const val YELLOW = 0xFFF5D10C.toInt()
    const val GREEN = 0xFF3CC274.toInt()
    const val LEVEL = 0xFFBDBDBD.toInt()
    const val TROUGH_YELLOW = 0xFF25231A.toInt()
    const val TROUGH_RED = 0xFF271C1F.toInt()
    const val HIST_S = 0xFF9E9E9E.toInt()
    const val HIST_M = 0xFF5E5E5E.toInt()
    const val PLOT = 0xFF151515.toInt()
    const val ACCENT = 0xFF3CC274.toInt()
}

/** 화면 표시 전용 설정 (R9 앱에만 저장). 계산에 영향을 주는 설정은 플러그인에 있음. */
object Prefs {
    private lateinit var sp: SharedPreferences
    fun init(ctx: Context) { sp = ctx.getSharedPreferences("display", Context.MODE_PRIVATE) }

    private fun int(key: String, def: Int) = sp.getInt(key, def)
    private fun setInt(key: String, v: Int) { sp.edit().putInt(key, v).apply(); version++ }
    private fun bool(key: String, def: Boolean) = sp.getBoolean(key, def)
    private fun setBool(key: String, v: Boolean) { sp.edit().putBoolean(key, v).apply(); version++ }

    /** 설정이 바뀔 때마다 증가 → 뷰가 다시 그림 */
    @Volatile var version = 0
        private set

    // Loudness: Range 0=dB(linear) 1=dB(non-linear) 2=BS1771 3=EBU+9 4=EBU+18, Scale 0=Absolute 1=Relative
    var loudRange: Int get() = int("loudRange", 1); set(v) = setInt("loudRange", v)
    var loudScale: Int get() = int("loudScale", 0); set(v) = setInt("loudScale", v)

    // History
    var showI: Boolean get() = bool("showI", true); set(v) = setBool("showI", v)
    var showS: Boolean get() = bool("showS", true); set(v) = setBool("showS", v)
    var showM: Boolean get() = bool("showM", true); set(v) = setBool("showM", v)

    // Levels
    var levelType: Int get() = int("levelType", 0); set(v) = setInt("levelType", v)
    var levelScale: Int get() = int("levelScale", 1); set(v) = setInt("levelScale", v)
    var kScale: Int get() = int("kScale", 2); set(v) = setInt("kScale", v)
    var showPeakHold: Boolean get() = bool("showPeakHold", true); set(v) = setBool("showPeakHold", v)
    var peakHoldIdx: Int get() = int("peakHoldIdx", 3); set(v) = setInt("peakHoldIdx", v)
    var readout: Int get() = int("readout", 0); set(v) = setInt("readout", v) // 0=Peak hold 1=Peak 2=RMS
    var levelColor: Int get() = int("levelColor", 0); set(v) = setInt("levelColor", v)

    // Spectrum (표시)
    var specShowPeak: Boolean get() = bool("specShowPeak", true); set(v) = setBool("specShowPeak", v)
    var specPeakIdx: Int get() = int("specPeakIdx", 3); set(v) = setInt("specPeakIdx", v)
    var specRange: Int get() = int("specRange", 1); set(v) = setInt("specRange", v) // 0=60 1=90 2=120 dB

    // Spectrogram (표시)
    var sgMode: Int get() = int("sgMode", 0); set(v) = setInt("sgMode", v)       // 0=2D 1=3D
    var sgColor: Int get() = int("sgColor", 0); set(v) = setInt("sgColor", v)    // 0=Hot 1=Ice 2=Gray
    var sgSpeed: Int get() = int("sgSpeed", 1); set(v) = setInt("sgSpeed", v)    // 0=빠름 1=보통 2=느림
    var sgCamera: Int get() = int("sgCamera", 1); set(v) = setInt("sgCamera", v) // 0=Front 1=Diagonal 2=Side
    var sgFloor: Int get() = int("sgFloor", 1); set(v) = setInt("sgFloor", v)    // 0=-80 1=-100 2=-120 dB

    // Sound Field (표시)
    var sfMode: Int get() = int("sfMode", 0); set(v) = setInt("sfMode", v)       // 0=Polar Sample 1=Polar Level 2=Lissajous

    // 성능 (R9: SD660, RAM 3GB — 발열로 멈추지 않게)
    var fps60: Boolean get() = bool("fps60", false); set(v) = setBool("fps60", v)          // 기본 30fps
    var lowLatencyWifi: Boolean get() = bool("lowLatencyWifi", false); set(v) = setBool("lowLatencyWifi", v)

    // 레이아웃 캐시 (플러그인에 연결되기 전에도 마지막 배치로 표시)
    var layoutsJson: String get() = sp.getString("layoutsJson", "") ?: ""; set(v) { sp.edit().putString("layoutsJson", v).apply() }

    val peakHoldNames = arrayOf("5 ms", "250 ms", "500 ms", "1000 ms", "5000 ms", "Infinite")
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
    fun freq(f: Float): String = if (f >= 1000f) { val k = f / 1000f; if (k == k.toInt().toFloat()) "${k.toInt()}k" else String.format(Locale.US, "%.1fk", k) } else f.toInt().toString()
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
    /** @return 아직 움직이는 중이면 true */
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
fun android.graphics.Paint.fitTextSize(sample: String, width: Float, maxSize: Float, minSize: Float = 8f) {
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

/** Loudness 미터 눈금 (Insight 매뉴얼의 Range / Scale 옵션) */
class LoudScale(val range: Int, val relative: Boolean, val target: Float) {
    val lo: Float
    val hi: Float
    private val nonLinear = range == 1
    val ticks: List<Pair<Float, String>>

    init {
        when (range) {
            2 -> if (relative) { lo = target - 21f; hi = target + 9f } else { lo = -45f; hi = -14f }   // BS1771
            3 -> if (relative) { lo = target - 18f; hi = target + 9f } else { lo = -41f; hi = -14f }   // EBU +9
            4 -> if (relative) { lo = target - 36f; hi = target + 18f } else { lo = -59f; hi = -5f }   // EBU +18
            else -> { lo = -60f; hi = 0f }
        }
        ticks = buildTicks()
    }

    fun frac(v: Float): Float {
        if (v.isNaN() || v == Float.NEGATIVE_INFINITY) return 0f
        val f = ((v - lo) / (hi - lo)).coerceIn(0f, 1f)
        return if (nonLinear) 1f - sqrt(1f - f) else f
    }

    private fun buildTicks(): List<Pair<Float, String>> {
        val out = ArrayList<Pair<Float, String>>()
        if (nonLinear && !relative) {
            for (v in intArrayOf(0, -3, -6, -10, -15, -20, -30, -40, -50)) out.add(v.toFloat() to (if (v == 0) "0" else "−${-v}"))
            out.add(-60f to "−Inf")
            return out
        }
        val span = hi - lo
        val step = when { span <= 32f -> 3f; span <= 60f -> 6f; else -> 10f }
        if (relative) {
            var r = ceil((lo - target) / step) * step
            while (r <= hi - target + 1e-3f) {
                out.add((target + r) to (if (abs(r) < 1e-3f) "0" else String.format(Locale.US, "%+.0f", r).replace('-', '−')))
                r += step
            }
        } else {
            var a = ceil(lo / step) * step
            while (a <= hi + 1e-3f) { out.add(a to String.format(Locale.US, "%.0f", a).replace('-', '−')); a += step }
        }
        return out
    }

    fun label(v: Float): String = if (relative) Fmt.signed(v - target) else Fmt.lufs(v)
    fun key() = "$range/$relative/$target"
}

/** Levels 미터 눈금 */
class LevelScale(val type: Int, val prScale: Int, val k: Int) {
    val lo = -60f
    val hi = 0f
    val kRef: Float = when (k) { 0 -> 12f; 1 -> 14f; else -> 20f }
    val ticks: List<Pair<Float, String>> = buildTicks()

    fun frac(db: Float): Float {
        if (db.isNaN() || db == Float.NEGATIVE_INFINITY) return 0f
        val f = ((db - lo) / (hi - lo)).coerceIn(0f, 1f)
        return if (type == 0 && prScale == 1) 1f - sqrt(1f - f) else f
    }

    private fun buildTicks(): List<Pair<Float, String>> {
        val out = ArrayList<Pair<Float, String>>()
        if (type == 1) {
            var r = kRef
            while (r >= -kRef - 20f) {
                out.add((r - kRef) to (if (r == 0f) "0" else String.format(Locale.US, "%+.0f", r).replace('-', '−')))
                r -= if (r > -8f) 4f else 10f
            }
        } else if (prScale == 1) {
            for (v in intArrayOf(0, -10, -20, -40)) out.add(v.toFloat() to (if (v == 0) "0" else "−${-v}"))
            out.add(-60f to "−Inf")
        } else {
            var d = 0f
            while (d >= lo) { out.add(d to (if (d == 0f) "0" else "−${(-d).toInt()}")); d -= 6f }
        }
        return out
    }

    fun colorFor(db: Float, scheme: Int): Int {
        if (type == 1) {
            val rel = db + kRef
            return when { rel > 4f -> Col.RED; rel > 0f -> Col.YELLOW; else -> Col.GREEN }
        }
        if (db > 0f) return Col.RED
        return when (scheme) {
            1 -> Col.GREEN
            2 -> 0xFF64B5F6.toInt()
            else -> Col.LEVEL
        }
    }

    fun key() = "$type/$prScale/$k"
}

fun Float.isValid() = !isNaN() && this != Float.NEGATIVE_INFINITY
