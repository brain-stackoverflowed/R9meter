package com.r9meter.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import com.r9meter.model.MeterModel
import com.r9meter.model.PluginState
import kotlin.math.max

/**
 * Levels (스테레오, Insight 2와 같은 구성): L/R True Peak + RMS, 피크홀드, 위쪽 Peak/RMS 수치.
 * Scale: dB linear / non-linear / BS.1771 / EBU +9 / EBU +18, 또는 K-System.
 * 눈금 옆에 1~2 dB 간격 가이드 (특히 위쪽 0~−20 구간을 촘촘하게).
 * 더블탭: 피크홀드·Max Peak·클립 리셋.
 */
class LevelsView(ctx: Context, private val onOptions: () -> Unit) : MeterView(ctx) {
    override val title = "Levels"
    private val dispPeak = FloatArray(2) { Float.NEGATIVE_INFINITY }
    private val hold = FloatArray(2) { Float.NEGATIVE_INFINITY }
    private val maxPeak = FloatArray(2) { Float.NEGATIVE_INFINITY }
    private val holdAt = LongArray(2)
    private val dispRms = Array(2) { Smoother(0.05f) }
    private val clip = BooleanArray(2)
    private val peakText = Array(2) { CachedText(Fmt::lufs) }
    private val rmsText = Array(2) { CachedText(Fmt::lufs) }
    private val peaks = FloatArray(10)
    private val xs = FloatArray(2)

    private val trough = Paints.fill(Col.TROUGH)
    private val fill = Paints.fill(Col.LEVEL)
    private val holdPaint = Paints.stroke(Col.RED, 2.5f * d)
    private val topLine = Paints.stroke(0xFF3A3D42.toInt(), 3f * d)
    private val rule = Paints.stroke(Col.TICK, 1f * d)
    private val tickText = Paints.text(Col.TICK, 10.5f * d, Paints.bold, Paint.Align.RIGHT)  // 축 숫자 오른쪽 정렬
    private val readText = Paints.text(Col.TEXT, 12.5f * d, Paints.bold, Paint.Align.CENTER)
    private val readLabel = Paints.text(Col.TEXT, 10.5f * d, align = Paint.Align.RIGHT)
    private val chText = Paints.text(Col.DIM, 12f * d, align = Paint.Align.CENTER)
    private val targetLine = Paints.dashed(Col.RED, 1.5f * d)
    private val r = RectF()
    private var dbScale: DbScale? = null
    private var kScale: KScale? = null
    private var lastState: PluginState? = null
    private var lastSeq = -1L
    private var active = true
    private var mapShader: android.graphics.Shader? = null
    private var mapKey = 0f

    private fun paintFor(db: Float, useMap: Boolean) {
        if (useMap && db <= 0f) { fill.shader = mapShader; fill.color = Col.LEVEL }
        else { fill.shader = null; fill.color = color(db) }
    }

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onDoubleTap(e: MotionEvent): Boolean {
            java.util.Arrays.fill(hold, Float.NEGATIVE_INFINITY)
            java.util.Arrays.fill(maxPeak, Float.NEGATIVE_INFINITY)
            java.util.Arrays.fill(clip, false)
            invalidate()
            return true
        }
    })

    override fun onTouchEvent(event: MotionEvent) = gestures.onTouchEvent(event)
    override fun showOptions() = onOptions()
    override fun needsRedraw() = active || MeterModel.levelsSeq != lastSeq || MeterModel.state !== lastState || layoutOrPrefsChanged()

    private fun color(db: Float): Int {
        val k = kScale
        if (Prefs.levelType == 1 && k != null) return k.color(db)
        if (db > 0f) return Col.RED
        return when (Prefs.levelColor) { 1 -> Col.GREEN; 2 -> 0xFF64B5F6.toInt(); else -> Col.LEVEL }
    }

    override fun onDraw(c: Canvas) {
        lastState = MeterModel.state
        lastSeq = MeterModel.levelsSeq
        val dt = frameDt
        val n = MeterModel.takePeaks(peaks).coerceIn(1, 2)
        val rms = MeterModel.rms
        val kType = Prefs.levelType == 1
        if (kType) { if (kScale?.k != Prefs.kScale) kScale = KScale(Prefs.kScale) }
        else if (dbScale?.kind != Prefs.levelScale) dbScale = DbScale(Prefs.levelScale, loudness = false)
        val ks = kScale
        val ds = dbScale
        fun frac(db: Float) = if (kType && ks != null) ks.frac(db) else ds?.frac(db) ?: 0f

        val holdMs = Prefs.peakHoldMs[Prefs.peakHoldIdx.coerceIn(0, 5)]
        val nowMs = System.nanoTime() / 1_000_000
        var moving = false
        for (ch in 0 until n) {
            val p = Fmt.db(peaks[ch])
            val fallen = if (dispPeak[ch].isValid()) dispPeak[ch] - 24f * dt else Float.NEGATIVE_INFINITY
            dispPeak[ch] = if (fallen < -70f) p else max(p, fallen)
            if (dispPeak[ch].isValid()) moving = true
            if (p.isValid() && (p >= hold[ch] || !hold[ch].isValid())) { hold[ch] = p; holdAt[ch] = nowMs }
            else if (holdMs != Long.MAX_VALUE && nowMs - holdAt[ch] > holdMs) hold[ch] = dispPeak[ch]
            if (p.isValid() && (p > maxPeak[ch] || !maxPeak[ch].isValid())) maxPeak[ch] = p
            if (p > 0f) clip[ch] = true
            val rd = Fmt.db(rms[ch])
            if (dispRms[ch].step(if (rd.isValid()) rd else -100f, dt)) moving = true
        }
        active = moving

        c.drawColor(Col.PANEL)
        val st = MeterModel.state
        val pad = 8f * d
        val w = width.toFloat()
        val scaleW = 34f * d
        val gap = 6f * d
        // 넓으면 Insight처럼 막대마다 오른쪽 눈금, 좁으면 가운데 공용 눈금
        val perBar = w >= 230f * d
        val barW: Float
        if (perBar) {
            barW = ((w - pad * 2 - 40f * d - scaleW * 2 - gap * 3) / 2f).coerceIn(14f * d, 70f * d)
            val groupW = 40f * d + (barW + gap + scaleW) * 2 + gap
            val gx = (w - groupW) / 2f + 40f * d
            xs[0] = gx; xs[1] = gx + barW + gap + scaleW + gap
        } else {
            barW = ((w - pad * 2 - scaleW - gap * 2) / 2f).coerceIn(10f * d, 64f * d)
            val gx = (w - (barW * 2 + scaleW + gap * 2)) / 2f
            xs[0] = gx; xs[1] = gx + barW + gap + scaleW + gap
        }

        readText.fitTextSize("−88.8", barW + gap, 13f * d, 9f * d)
        val line1 = pad + readText.textSize
        val line2 = line1 + readText.textSize * 1.3f
        val top = line2 + 8f * d
        val bottom = height - pad - chText.textSize - 6f * d
        if (bottom - top < 20f * d) return
        fun yOf(db: Float) = bottom - frac(db) * (bottom - top)

        // 수치 라벨
        val labelX = if (perBar) xs[0] - 6f * d else xs[0] + barW + gap + scaleW / 2f + readLabel.measureText("Peak") / 2f
        if (!isSmall) {   // 작은 패널: 라벨 없이 숫자만
            c.drawText("Peak", labelX, line1, readLabel)
            c.drawText("RMS", labelX, line2, readLabel)
        }

        fun drawScale(x: Float) {
            if (!kType && ds != null) for (gv in ds.guides) { val gy = yOf(gv); c.drawLine(x, gy, x + 3f * d, gy, rule) }
            val ticks = if (kType && ks != null) ks.ticks else ds?.ticks ?: emptyList()
            for (ti in ticks.indices) {
                val (tv, label) = ticks[ti]
                val ty = yOf(tv)
                c.drawLine(x, ty, x + 6f * d, ty, rule)
                if (isSmall && ti % 2 == 1) continue   // 작은 패널: 눈금 숫자 절반만
                c.drawText(label, x + 9f * d + tickText.measureText("−Inf"), ty + tickText.textSize * 0.35f, tickText)
            }
        }
        if (!perBar) drawScale(xs[0] + barW + gap)

        val kOff = if (kType && ks != null) ks.kRef else 0f
        // 테마 컬러맵 막대 (Peak+RMS일 때)
        val useMap = Themes.levelStyle == 1 && !kType
        if (useMap && mapKey != top * 7f + bottom) { mapKey = top * 7f + bottom; mapShader = Themes.verticalShader(top, bottom, 0.3f) }
        for (ch in 0 until n) {
            val x0 = xs[ch]
            val x1 = x0 + barW
            r.set(x0, top, x1, bottom); c.drawRect(r, trough)
            c.drawLine(x0, top, x1, top, topLine)
            val rmsDb = dispRms[ch].value
            if (rmsDb > -99f) { paintFor(rmsDb, useMap); fill.alpha = 255; r.set(x0, yOf(rmsDb), x1, bottom); c.drawRect(r, fill) }
            val pk = dispPeak[ch]
            if (pk.isValid() && pk > rmsDb) { paintFor(pk, useMap); fill.alpha = 80; r.set(x0, yOf(pk), x1, yOf(rmsDb)); c.drawRect(r, fill) }
            if (clip[ch]) { fill.shader = null; fill.color = Col.RED; fill.alpha = 255; r.set(x0, top, x1, top + 4f * d); c.drawRect(r, fill) }
            if (Prefs.showPeakHold && hold[ch].isValid()) { val y = yOf(hold[ch]); c.drawLine(x0, y, x1, y, holdPaint) }
            if (!kType && st.peakTarget < 0f) { val y = yOf(st.peakTarget); c.drawLine(x0, y, x1, y, targetLine) }
            if (perBar) drawScale(x1 + 4f * d)

            val peakVal = when (Prefs.readout) { 1 -> hold[ch]; 2 -> dispPeak[ch]; else -> maxPeak[ch] }
            readText.color = if (peakVal.isValid() && peakVal > st.peakTarget) Col.RED else Col.TEXT
            val cxb = (x0 + x1) / 2
            c.drawText(peakText[ch].get(if (peakVal.isValid()) peakVal + kOff else peakVal), cxb, line1, readText)
            readText.color = Col.DIM
            c.drawText(rmsText[ch].get(if (rmsDb > -99f) rmsDb + kOff else Float.NEGATIVE_INFINITY), cxb, line2, readText)
            c.drawText(if (n == 1) "M" else if (ch == 0) "L" else "R", cxb, height - pad - 2f * d, chText)
        }
    }
}
