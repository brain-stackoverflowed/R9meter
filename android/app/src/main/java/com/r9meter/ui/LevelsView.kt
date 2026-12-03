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
 * Levels 패널 (스테레오 전용): L/R RMS(진한 막대) + True Peak(연한 막대), 피크홀드, 위쪽 수치.
 * 눈금은 두 막대 사이에 하나만 둬서 좁은 칸에서도 막대가 넓게 보이게.
 * 더블탭: 피크홀드·클립 리셋.
 */
class LevelsView(ctx: Context, private val onOptions: () -> Unit) : MeterView(ctx) {
    override val title = "Levels"
    private val dispPeak = FloatArray(2) { Float.NEGATIVE_INFINITY }
    private val hold = FloatArray(2) { Float.NEGATIVE_INFINITY }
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
    private val tickText = Paints.text(Col.TICK, 10f * d, align = Paint.Align.CENTER)
    private val readText = Paints.text(Col.TEXT, 13f * d, align = Paint.Align.CENTER)
    private val readLabel = Paints.text(Col.DIM, 10f * d, align = Paint.Align.CENTER)
    private val chText = Paints.text(Col.DIM, 12f * d, align = Paint.Align.CENTER)
    private val targetLine = Paints.dashed(Col.RED, 1.5f * d)
    private val r = RectF()
    private var scale: LevelScale? = null
    private var lastState: PluginState? = null
    private var lastSeq = -1L
    private var active = true

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onDoubleTap(e: MotionEvent): Boolean {
            java.util.Arrays.fill(hold, Float.NEGATIVE_INFINITY)
            java.util.Arrays.fill(clip, false)
            invalidate()
            return true
        }
    })

    override fun onTouchEvent(event: MotionEvent) = gestures.onTouchEvent(event)
    override fun showOptions() = onOptions()
    override fun needsRedraw() = active || MeterModel.levelsSeq != lastSeq || MeterModel.state !== lastState || layoutOrPrefsChanged()

    override fun onDraw(c: Canvas) {
        lastState = MeterModel.state
        lastSeq = MeterModel.levelsSeq
        val dt = frameDt
        val n = MeterModel.takePeaks(peaks).coerceIn(1, 2)
        val rms = MeterModel.rms
        var sc = scale
        if (sc == null || sc.type != Prefs.levelType || sc.prScale != Prefs.levelScale || sc.k != Prefs.kScale) {
            sc = LevelScale(Prefs.levelType, Prefs.levelScale, Prefs.kScale); scale = sc
        }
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
            if (p > 0f) clip[ch] = true
            val rd = Fmt.db(rms[ch])
            if (dispRms[ch].step(if (rd.isValid()) rd else -100f, dt)) moving = true
        }
        active = moving

        c.drawColor(Col.PANEL)
        val st = MeterModel.state
        val pad = 8f * d
        val w = width.toFloat()
        val scaleW = 30f * d
        val gap = 6f * d
        val barW = ((w - pad * 2 - scaleW - gap * 2) / 2f).coerceIn(10f * d, 64f * d)
        val groupW = barW * 2 + scaleW + gap * 2
        val gx = (w - groupW) / 2f
        xs[0] = gx
        xs[1] = gx + barW + gap + scaleW + gap
        val cxScale = gx + barW + gap + scaleW / 2f

        readText.fitTextSize("−88.8", barW + gap, 14f * d, 9f * d)
        val readH = readText.textSize * 2.6f
        val top = pad + readH + 6f * d
        val bottom = height - pad - chText.textSize - 6f * d
        if (bottom - top < 20f * d) return
        fun yOf(db: Float) = bottom - sc.frac(db) * (bottom - top)

        c.drawText("Peak", cxScale, pad + readText.textSize * 0.95f, readLabel)
        c.drawText("RMS", cxScale, pad + readText.textSize * 2.2f, readLabel)
        for ((db, label) in sc.ticks) c.drawText(label, cxScale, yOf(db) + tickText.textSize * 0.35f, tickText)

        val kOff = if (Prefs.levelType == 1) sc.kRef else 0f
        for (ch in 0 until n) {
            val x0 = xs[ch]
            val x1 = x0 + barW
            r.set(x0, top, x1, bottom); c.drawRect(r, trough)
            val rmsDb = dispRms[ch].value
            if (rmsDb > -99f) {
                fill.color = sc.colorFor(rmsDb, Prefs.levelColor); fill.alpha = 255
                r.set(x0, yOf(rmsDb), x1, bottom); c.drawRect(r, fill)
            }
            val pk = dispPeak[ch]
            if (pk.isValid() && pk > rmsDb) {
                fill.color = sc.colorFor(pk, Prefs.levelColor); fill.alpha = 80
                r.set(x0, yOf(pk), x1, yOf(rmsDb)); c.drawRect(r, fill)
            }
            if (clip[ch]) { fill.color = Col.RED; fill.alpha = 255; r.set(x0, top, x1, top + 4f * d); c.drawRect(r, fill) }
            if (Prefs.showPeakHold && hold[ch].isValid()) { val y = yOf(hold[ch]); c.drawLine(x0, y, x1, y, holdPaint) }
            if (Prefs.levelType == 0 && st.peakTarget < 0f) { val y = yOf(st.peakTarget); c.drawLine(x0, y, x1, y, targetLine) }

            val peakVal = if (Prefs.readout == 1) dispPeak[ch] else hold[ch]
            readText.color = if (peakVal.isValid() && peakVal > st.peakTarget) Col.RED else Col.TEXT
            val cx = (x0 + x1) / 2
            c.drawText(peakText[ch].get(if (peakVal.isValid()) peakVal + kOff else peakVal), cx, pad + readText.textSize * 0.95f, readText)
            readText.color = Col.TEXT
            c.drawText(rmsText[ch].get(if (rmsDb > -99f) rmsDb + kOff else Float.NEGATIVE_INFINITY), cx, pad + readText.textSize * 2.2f, readText)
            c.drawText(if (n == 1) "M" else if (ch == 0) "L" else "R", cx, height - pad - 2f * d, chText)
        }
    }
}
