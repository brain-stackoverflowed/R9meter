package com.r9meter.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import com.r9meter.model.MeterModel
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Oscilloscope (MiniMeters 스타일): 가장 즉각적인 파형 (모노 = (L+R)/2).
 *  - Follow Pitch (PC): 주기를 추적해 상승 영점에서 시작 → 파형이 멈춰 보임
 *  - Cycle: Multi = 약 85 ms 창 전체 · Single = 2주기만 확대
 *  - Auto Gain: 작은 소리도 화면 높이에 맞춤
 */
class OscilloscopeView(ctx: Context, private val onOptions: () -> Unit) : MeterView(ctx) {
    override val title = "Oscilloscope"
    private val buf = FloatArray(1024)
    private val path = Path()
    private val plotBg = Paints.fill(Col.PLOT)
    private val grid = Paints.stroke(Col.GRID, 1f * d)
    private val glow = Paints.stroke(Col.LINE, 4f * d).apply { alpha = 50 }
    private val line = Paints.stroke(Col.LINE, 1.6f * d)
    private val info = Paints.text(Col.DIM, 11f * d, Paints.bold)
    private var lastSeq = -1L
    private var gain = 1f
    private val infoText = CachedText { hz -> if (hz <= 0f) "" else String.format(Locale.US, "%.1f Hz · %s", hz, note(hz)) }

    override fun showOptions() = onOptions()
    override fun needsRedraw() = MeterModel.scope.scopeSeq != lastSeq || layoutOrPrefsChanged()

    private val pills = Array(3) { android.graphics.RectF() }
    private val pillBg = Paints.fill(Col.BUTTON)
    private val pillOn = Paints.fill(0xFF4A4D52.toInt())
    private val pillText = Paints.text(Col.TEXT, 11f * d, Paints.bold, android.graphics.Paint.Align.CENTER)
    private val infoC = Paints.text(Col.DIM, 13f * d, Paints.bold, android.graphics.Paint.Align.CENTER)

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) return pills.any { it.contains(e.x, e.y) }
        if (e.actionMasked == android.view.MotionEvent.ACTION_UP) {
            when {
                pills[0].contains(e.x, e.y) -> Prefs.oscCycle = 0
                pills[1].contains(e.x, e.y) -> Prefs.oscCycle = 1
                pills[2].contains(e.x, e.y) -> Prefs.oscAutoGain = !Prefs.oscAutoGain
            }
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        val sc = MeterModel.scope
        lastSeq = sc.scopeSeq
        val total = sc.copyScope(buf)
        c.drawColor(Col.PANEL)
        val pad = 6f * d
        val hz = if (sc.period > 0) sc.sampleRate / sc.period else 0f
        val vertical = height > width * 1.2f   // 세로로 긴 패널(최대 크기): 시간이 위→아래

        // 퀵 설정 (큰 패널에서만): Multi / Single / Auto Gain
        var bottom = height - pad
        if (isLarge) {
            val ph = pillText.textSize + 12f * d
            val labels = arrayOf("Multi", "Single", "Auto Gain")
            val ws = FloatArray(3) { pillText.measureText(labels[it]) + 18f * d }
            var x = (width - (ws.sum() + 12f * d)) / 2
            val y = height - pad - ph
            for (k in 0 until 3) {
                pills[k].set(x, y, x + ws[k], y + ph)
                val on = if (k == 2) Prefs.oscAutoGain else Prefs.oscCycle == k
                c.drawRoundRect(pills[k], 6f * d, 6f * d, if (on) pillOn else pillBg)
                c.drawText(labels[k], pills[k].centerX(), pills[k].centerY() + pillText.textSize * 0.35f, pillText)
                x += ws[k] + 6f * d
            }
            bottom = y - 8f * d
        } else for (p in pills) p.setEmpty()

        var left = pad; var right = width - pad; var top = pad
        if (vertical) {
            c.drawText(infoText.get(hz), width / 2f, top + infoC.textSize, infoC)
            top += infoC.textSize + 8f * d
        } else {
            // 2:1 비율 유지 — 남는 공간은 여백
            val aw = right - left; val ah = bottom - top
            if (aw > ah * 2f) { val w2 = ah * 2f; left += (aw - w2) / 2; right = left + w2 }
            else { val h2 = aw / 2f; top += (ah - h2) / 2; bottom = top + h2 }
        }
        c.drawRect(left, top, right, bottom, plotBg)
        if (vertical) {
            val cx = (left + right) / 2; val amp = (right - left) / 2 * 0.92f
            c.drawLine(cx, top, cx, bottom, grid)
            c.drawLine(cx - amp / 2, top, cx - amp / 2, bottom, grid)
            c.drawLine(cx + amp / 2, top, cx + amp / 2, bottom, grid)
        } else {
            val cy = (top + bottom) / 2; val amp = (bottom - top) / 2 * 0.92f
            c.drawLine(left, cy, right, cy, grid)
            c.drawLine(left, cy - amp / 2, right, cy - amp / 2, grid)
            c.drawLine(left, cy + amp / 2, right, cy + amp / 2, grid)
        }
        if (total < 2) return

        val periodDec = sc.period / 4
        val n = if (Prefs.oscCycle == 1 && periodDec in 2..(total / 2)) min(total, periodDec * 2) else total
        var peak = 1e-5f
        for (k in 0 until n) peak = max(peak, abs(buf[k]))
        // 자동 게인: 천천히 따라가서 화면이 출렁이지 않게
        val target = if (Prefs.oscAutoGain) 1f / peak else 1f
        gain += (target - gain) * (if (target < gain) 0.5f else 0.08f)

        path.reset()
        val len = if (vertical) bottom - top else right - left
        val step = max(1, n / len.toInt().coerceAtLeast(1))
        var k = 0
        var first = true
        while (k < n) {
            val t = k.toFloat() / (n - 1)
            val a = (buf[k] * gain).coerceIn(-1.05f, 1.05f)
            val x: Float; val y: Float
            if (vertical) {
                val cx = (left + right) / 2; val amp = (right - left) / 2 * 0.92f
                x = cx + a * amp; y = top + t * (bottom - top)
            } else {
                val cy = (top + bottom) / 2; val amp = (bottom - top) / 2 * 0.92f
                x = left + t * (right - left); y = cy - a * amp
            }
            if (first) { path.moveTo(x, y); first = false } else path.lineTo(x, y)
            k += step
        }
        c.save(); c.clipRect(left, top, right, bottom)
        c.drawPath(path, glow)
        c.drawPath(path, line)
        c.restore()
        if (!vertical) c.drawText(infoText.get(hz), left + 6f * d, top + info.textSize + 4f * d, info)
    }

    private fun note(f: Float): String {
        val midi = 69.0 + 12.0 * ln(f / 440.0) / ln(2.0)
        val m = Math.round(midi).toInt()
        return NOTES[((m % 12) + 12) % 12] + (m / 12 - 1)
    }

    companion object { private val NOTES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B") }
}
