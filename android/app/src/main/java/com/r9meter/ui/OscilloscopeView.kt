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

    override fun onDraw(c: Canvas) {
        val sc = MeterModel.scope
        lastSeq = sc.scopeSeq
        val total = sc.copyScope(buf)
        c.drawColor(Col.PANEL)
        val pad = 6f * d
        val left = pad; val right = width - pad; val top = pad; val bottom = height - pad
        c.drawRect(left, top, right, bottom, plotBg)
        val cy = (top + bottom) / 2
        val amp = (bottom - top) / 2 * 0.92f
        c.drawLine(left, cy, right, cy, grid)
        c.drawLine(left, cy - amp / 2, right, cy - amp / 2, grid)
        c.drawLine(left, cy + amp / 2, right, cy + amp / 2, grid)
        if (total < 2) return

        val periodDec = sc.period / 4
        val n = if (Prefs.oscCycle == 1 && periodDec in 2..(total / 2)) min(total, periodDec * 2) else total
        var peak = 1e-5f
        for (k in 0 until n) peak = max(peak, abs(buf[k]))
        // 자동 게인: 천천히 따라가서 화면이 출렁이지 않게
        val target = if (Prefs.oscAutoGain) 1f / peak else 1f
        gain += (target - gain) * (if (target < gain) 0.5f else 0.08f)

        path.reset()
        val w = right - left
        val step = max(1, n / w.toInt().coerceAtLeast(1))
        var k = 0
        var first = true
        while (k < n) {
            val x = left + k.toFloat() / (n - 1) * w
            val y = cy - (buf[k] * gain).coerceIn(-1.05f, 1.05f) * amp
            if (first) { path.moveTo(x, y); first = false } else path.lineTo(x, y)
            k += step
        }
        c.save(); c.clipRect(left, top, right, bottom)
        c.drawPath(path, glow)
        c.drawPath(path, line)
        c.restore()
        val hz = if (sc.period > 0) sc.sampleRate / sc.period else 0f
        c.drawText(infoText.get(hz), left + 6f * d, top + info.textSize + 4f * d, info)
    }

    private fun note(f: Float): String {
        val midi = 69.0 + 12.0 * ln(f / 440.0) / ln(2.0)
        val m = Math.round(midi).toInt()
        return NOTES[((m % 12) + 12) % 12] + (m / 12 - 1)
    }

    companion object { private val NOTES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B") }
}
