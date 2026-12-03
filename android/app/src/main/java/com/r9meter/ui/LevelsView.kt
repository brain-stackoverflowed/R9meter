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
 * Levels 패널 (Insight 2 스타일): 채널별 True Peak + RMS, 피크홀드, 수치.
 * 더블탭: 피크홀드 리셋 (Infinite일 때 Insight의 더블클릭과 동일).
 */
class LevelsView(ctx: Context, private val onOptions: () -> Unit) : MeterView(ctx) {
    override val title = "Levels"
    private val maxCh = 10
    private val dispPeak = FloatArray(maxCh) { Float.NEGATIVE_INFINITY }
    private val hold = FloatArray(maxCh) { Float.NEGATIVE_INFINITY }
    private val holdAt = LongArray(maxCh)
    private val dispRms = Array(maxCh) { Smoother(0.05f) }
    private val clip = BooleanArray(maxCh)
    private val peakText = Array(maxCh) { CachedText(Fmt::lufs) }
    private val rmsText = Array(maxCh) { CachedText(Fmt::lufs) }

    private val trough = Paints.fill(Col.TROUGH)
    private val fill = Paints.fill(Col.LEVEL)
    private val holdPaint = Paints.stroke(Col.RED, 2.5f * d)
    private val tickText = Paints.text(Col.TICK, 11f * d)
    private val readText = Paints.text(Col.TEXT, 13f * d, align = Paint.Align.CENTER)
    private val readLabel = Paints.text(Col.TEXT, 12f * d, Paints.bold)
    private val chText = Paints.text(Col.DIM, 13f * d, align = Paint.Align.CENTER)
    private val targetLine = Paints.dashed(Col.RED, 1.5f * d)
    private val r = RectF()
    private var scale: LevelScale? = null
    private var lastState: PluginState? = null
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

    // 미터가 내려가는 중(active)이거나 새 데이터가 있으면 다시 그림
    private var lastSeq = -1L
    override fun needsRedraw() = active || MeterModel.levelsSeq != lastSeq || MeterModel.state !== lastState || layoutOrPrefsChanged()

    override fun onDraw(c: Canvas) {
        lastState = MeterModel.state
        lastSeq = MeterModel.levelsSeq
        val dt = frameDt
        val peaks = MeterModel.takePeaks()
        val rms = MeterModel.rms
        val n = minOf(peaks.size, maxCh).coerceAtLeast(1)
        var sc = scale
        if (sc == null || sc.type != Prefs.levelType || sc.prScale != Prefs.levelScale || sc.k != Prefs.kScale) {
            sc = LevelScale(Prefs.levelType, Prefs.levelScale, Prefs.kScale); scale = sc
        }
        val holdMs = Prefs.peakHoldMs[Prefs.peakHoldIdx.coerceIn(0, 5)]
        val nowMs = System.nanoTime() / 1_000_000
        var moving = false

        for (ch in 0 until n) {
            val p = Fmt.db(peaks.getOrElse(ch) { 0f })
            val fallen = if (dispPeak[ch].isValid()) dispPeak[ch] - 24f * dt else Float.NEGATIVE_INFINITY
            dispPeak[ch] = if (fallen < -70f) maxOf(p, Float.NEGATIVE_INFINITY) else max(p, fallen)
            if (dispPeak[ch].isValid()) moving = true
            if (p.isValid() && (p >= hold[ch] || !hold[ch].isValid())) { hold[ch] = p; holdAt[ch] = nowMs }
            else if (holdMs != Long.MAX_VALUE && nowMs - holdAt[ch] > holdMs) hold[ch] = dispPeak[ch]
            if (p > 0f) clip[ch] = true
            if (dispRms[ch].step(Fmt.db(rms.getOrElse(ch) { 0f }).let { if (it.isValid()) it else -100f }, dt)) moving = true
        }
        active = moving

        c.drawColor(Col.PANEL)
        val st = MeterModel.state
        val pad = 10f * d
        val readH = 36f * d
        val labelH = 20f * d
        val top = pad + readH + 6f * d
        val bottom = height - pad - labelH
        val scaleW = 36f * d
        val left = pad + 40f * d
        val right = width - pad
        val slotW = (right - left) / n
        val barW = minOf(slotW - scaleW - 6f * d, 70f * d).coerceAtLeast(8f * d)
        fun yOf(db: Float) = bottom - sc.frac(db) * (bottom - top)

        c.drawText("Peak", pad, pad + readText.textSize, readLabel)
        c.drawText("RMS", pad, pad + readText.textSize * 2.3f, readLabel)

        for (ch in 0 until n) {
            val x0 = left + ch * slotW + (slotW - barW - scaleW) / 2f
            val x1 = x0 + barW
            r.set(x0, top, x1, bottom); c.drawRect(r, trough)

            val rmsDb = dispRms[ch].value
            if (rmsDb > -99f) {
                fill.color = sc.colorFor(rmsDb, Prefs.levelColor); fill.alpha = 255
                r.set(x0, yOf(rmsDb), x1, bottom); c.drawRect(r, fill)
            }
            val pk = dispPeak[ch]
            if (pk.isValid() && pk > rmsDb) {
                fill.color = sc.colorFor(pk, Prefs.levelColor); fill.alpha = 90
                r.set(x0, yOf(pk), x1, yOf(rmsDb)); c.drawRect(r, fill)
            }
            if (clip[ch]) { fill.color = Col.RED; fill.alpha = 255; r.set(x0, top, x1, top + 4f * d); c.drawRect(r, fill) }
            if (Prefs.showPeakHold && hold[ch].isValid()) {
                val y = yOf(hold[ch])
                c.drawLine(x0, y, x1, y, holdPaint)
            }
            for ((db, label) in sc.ticks) c.drawText(label, x1 + 6f * d, yOf(db) + tickText.textSize * 0.35f, tickText)

            // 수치: Peak(홀드/현재), RMS
            val peakVal = when (Prefs.readout) { 1 -> dispPeak[ch]; else -> hold[ch] }
            val kOff = if (Prefs.levelType == 1) sc.kRef else 0f
            readText.color = if (peakVal.isValid() && peakVal > st.peakTarget) Col.RED else Col.TEXT
            c.drawText(peakText[ch].get(if (peakVal.isValid()) peakVal + kOff else peakVal), (x0 + x1) / 2, pad + readText.textSize, readText)
            readText.color = Col.TEXT
            c.drawText(rmsText[ch].get(if (rmsDb > -99f) rmsDb + kOff else Float.NEGATIVE_INFINITY), (x0 + x1) / 2, pad + readText.textSize * 2.3f, readText)
            c.drawText(channelName(ch, n), (x0 + x1) / 2, height - pad - 3f * d, chText)

            if (Prefs.levelType == 0 && st.peakTarget < 0f) {
                val y = yOf(st.peakTarget)
                c.drawLine(x0, y, x1, y, targetLine)
            }
        }
    }

    private fun channelName(ch: Int, n: Int): String = when (n) {
        1 -> "M"
        2 -> if (ch == 0) "L" else "R"
        else -> CH_NAMES.getOrElse(ch) { "${ch + 1}" }
    }

    companion object { private val CH_NAMES = arrayOf("L", "R", "C", "LFE", "Ls", "Rs", "Lrs", "Rrs", "Ltf", "Rtf") }
}
