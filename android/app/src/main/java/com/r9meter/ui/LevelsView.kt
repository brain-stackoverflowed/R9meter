package com.r9meter.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import com.r9meter.model.MeterModel
import kotlin.math.max

/**
 * 채널별 True Peak + RMS 막대 (Insight의 Levels 패널).
 * 더블탭: 피크홀드/클립 표시 리셋.
 */
class LevelsView(ctx: Context, private val compact: Boolean = false) : View(ctx) {
    private val maxCh = 10
    private val dispPeak = FloatArray(maxCh) { Float.NEGATIVE_INFINITY }
    private val hold = FloatArray(maxCh) { Float.NEGATIVE_INFINITY }
    private val holdAt = LongArray(maxCh)
    private val clip = BooleanArray(maxCh)
    private var lastNanos = 0L

    private val d = resources.displayMetrics.density
    private val bg = Paints.fill(Col.PANEL)
    private val trough = Paints.fill(0xFF0B0D11.toInt())
    private val fill = Paints.fill(Col.GREEN)
    private val peakFill = Paints.fill(Col.GREEN)
    private val holdPaint = Paints.stroke(Col.TEXT, 2f * d)
    private val tick = Paints.stroke(Col.GRID, 1f * d)
    private val tickText = Paints.text(Col.DIM, (if (compact) 10f else 12f) * d, align = Paint.Align.RIGHT)
    private val readText = Paints.text(Col.TEXT, (if (compact) 13f else 18f) * d, bold = true, align = Paint.Align.CENTER)
    private val chText = Paints.text(Col.DIM, (if (compact) 11f else 14f) * d, align = Paint.Align.CENTER)
    private val targetLine = Paints.dashed(Col.RED, 1.5f * d)
    private val clipOn = Paints.fill(Col.RED)
    private val clipOff = Paints.fill(0xFF2A2F38.toInt())
    private val r = RectF()

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onDoubleTap(e: MotionEvent): Boolean {
            java.util.Arrays.fill(hold, Float.NEGATIVE_INFINITY)
            java.util.Arrays.fill(clip, false)
            return true
        }
    })

    override fun onTouchEvent(event: MotionEvent) = gestures.onTouchEvent(event)

    override fun onDraw(c: Canvas) {
        val now = System.nanoTime()
        val dt = if (lastNanos == 0L) 0f else ((now - lastNanos) / 1e9f).coerceAtMost(0.2f)
        lastNanos = now

        val peaks = MeterModel.takePeaks()
        val rms = MeterModel.rms
        val n = minOf(peaks.size, maxCh).coerceAtLeast(1)
        val scale = LevelScale(Prefs.levelType, Prefs.levelScale, Prefs.kScale)
        val holdMs = Prefs.peakHoldMs[Prefs.peakHoldIdx.coerceIn(0, 5)]
        val nowMs = now / 1_000_000

        // 발리스틱: 상승은 즉시, 하강은 20 dB/s
        for (ch in 0 until n) {
            val p = Fmt.db(peaks.getOrElse(ch) { 0f })
            dispPeak[ch] = max(p, if (dispPeak[ch].isValid()) dispPeak[ch] - 20f * dt else Float.NEGATIVE_INFINITY)
            if (p >= hold[ch] || !hold[ch].isValid()) { if (p.isValid()) { hold[ch] = p; holdAt[ch] = nowMs } }
            else if (holdMs != Long.MAX_VALUE && nowMs - holdAt[ch] > holdMs) hold[ch] = dispPeak[ch]
            if (p > 0f) clip[ch] = true
        }

        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bg)

        val pad = 8f * d
        val scaleW = 34f * d
        val readH = if (compact) 22f * d else 34f * d
        val clipH = 6f * d
        val labelH = if (compact) 16f * d else 22f * d
        val top = pad + readH + clipH + 4f * d
        val bottom = height - pad - labelH
        val left = pad + scaleW
        val right = width - pad
        val gap = 6f * d
        val barW = ((right - left) - gap * (n - 1)) / n
        fun yOf(db: Float) = bottom - scale.frac(db) * (bottom - top)

        // 눈금
        for ((db, label) in scale.ticks()) {
            val y = yOf(db)
            c.drawLine(left, y, right, y, tick)
            c.drawText(label, left - 4f * d, y + tickText.textSize * 0.35f, tickText)
        }

        val state = MeterModel.state
        for (ch in 0 until n) {
            val x0 = left + ch * (barW + gap)
            val x1 = x0 + barW
            r.set(x0, top, x1, bottom); c.drawRect(r, trough)

            // RMS: 넓은 막대
            val rmsDb = Fmt.db(rms.getOrElse(ch) { 0f })
            if (rmsDb.isValid()) {
                fill.color = scale.colorFor(rmsDb, Prefs.levelColor)
                fill.alpha = 255
                r.set(x0, yOf(rmsDb), x1, bottom); c.drawRect(r, fill)
            }
            // True peak: 같은 막대 위에 반투명으로
            if (dispPeak[ch].isValid()) {
                peakFill.color = scale.colorFor(dispPeak[ch], Prefs.levelColor)
                peakFill.alpha = 110
                val inset = barW * 0.18f
                r.set(x0 + inset, yOf(dispPeak[ch]), x1 - inset, bottom); c.drawRect(r, peakFill)
            }
            // 피크홀드
            if (Prefs.showPeakHold && hold[ch].isValid()) {
                val y = yOf(hold[ch])
                holdPaint.color = if (hold[ch] > state.peakTarget) Col.RED else Col.TEXT
                c.drawLine(x0, y, x1, y, holdPaint)
            }
            // 클립 표시 (0 dBTP 초과)
            r.set(x0, top - clipH - 2f * d, x1, top - 2f * d)
            c.drawRect(r, if (clip[ch]) clipOn else clipOff)

            // 수치
            val v = when (Prefs.readout) { 1 -> dispPeak[ch]; 2 -> rmsDb; else -> hold[ch] }
            readText.color = if (Prefs.readout != 2 && v.isValid() && v > state.peakTarget) Col.RED else Col.TEXT
            val shown = if (Prefs.levelType == 1 && v.isValid()) v + scale.kRef else v
            c.drawText(if (Prefs.levelType == 1) Fmt.signed(shown) else Fmt.lufs(shown), (x0 + x1) / 2, pad + readH * 0.8f, readText)

            c.drawText(channelName(ch, n), (x0 + x1) / 2, height - pad - 4f * d, chText)
        }

        // Peak 타깃 (음수일 때 Peak+RMS 모드에서 점선 — Insight와 동일)
        if (Prefs.levelType == 0 && state.peakTarget < 0f) {
            val y = yOf(state.peakTarget)
            c.drawLine(left, y, right, y, targetLine)
        }
    }

    private fun channelName(ch: Int, n: Int): String = when (n) {
        1 -> "M"
        2 -> if (ch == 0) "L" else "R"
        else -> arrayOf("L", "R", "C", "LFE", "Ls", "Rs", "Lrs", "Rrs", "Ltf", "Rtf").getOrElse(ch) { "${ch + 1}" }
    }
}
