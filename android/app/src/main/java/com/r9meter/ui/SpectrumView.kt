package com.r9meter.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.r9meter.model.MeterModel
import kotlin.math.ln
import kotlin.math.max

/**
 * Spectrum (Insight 2 스타일): Linear(선) / 1/3 Octave / Full Octave / Critical Bands(막대) + 피크홀드.
 * 계산(창 크기, 창 종류, 오버랩, 평균 시간)은 PC에서, 피크홀드와 표시 범위는 여기서.
 */
class SpectrumView(ctx: Context, private val onOptions: () -> Unit) : MeterView(ctx) {
    override val title = "Spectrum"
    private val plotBg = Paints.fill(0xFF14171C.toInt())
    private val grid = Paints.stroke(Col.GRID, 1f * d)
    private val tickText = Paints.text(Col.TICK, 11f * d)
    private val freqText = Paints.text(Col.TICK, 11f * d, align = Paint.Align.CENTER)
    private val line = Paints.stroke(Col.TEXT, 1.4f * d)
    private val area = Paints.fill(0x22E9EBEE)
    private val peakLine = Paints.stroke(0xFF6E7580.toInt(), 1f * d)
    private val bar = Paints.fill(0xFFB9BEC7.toInt())
    private val path = Path()
    private val fillPath = Path()
    private val r = RectF()

    private var disp = FloatArray(0)
    private var peak = FloatArray(0)
    private var peakAt = LongArray(0)
    private var lastType = -1
    private var lastSeq = -1L
    private var animating = false
    private var xs = FloatArray(0)
    private var xsKey = 0f

    override fun showOptions() = onOptions()
    override fun needsRedraw() = MeterModel.spectrumSeq != lastSeq || animating || layoutOrPrefsChanged()

    override fun onDraw(c: Canvas) {
        lastSeq = MeterModel.spectrumSeq
        c.drawColor(Col.PANEL)
        val pad = 8f * d
        val left = pad
        val right = width - pad - 32f * d
        val top = pad
        val bottom = height - pad - freqText.textSize - 6f * d
        r.set(left, top, right, bottom); c.drawRect(r, plotBg)

        val dbHi = 0f
        val dbLo = when (Prefs.specRange) { 0 -> -60f; 2 -> -120f; else -> -90f }
        fun yOf(db: Float) = bottom - ((db - dbLo) / (dbHi - dbLo)).coerceIn(0f, 1f) * (bottom - top)
        val fMin = 20f
        val fMax = MeterModel.spectrum?.fMax ?: 20000f
        val lnMin = ln(fMin); val lnSpan = ln(fMax) - lnMin
        fun xOf(f: Float) = left + ((ln(f) - lnMin) / lnSpan).coerceIn(0f, 1f) * (right - left)

        // 눈금
        var db = 0f
        val step = if (dbLo <= -120f) 20f else if (bottom - top < 120f * d) 30f else 10f
        while (db >= dbLo) {
            val y = yOf(db)
            c.drawLine(left, y, right, y, grid)
            if (db.toInt() % (if (step < 20f) 20 else step.toInt()) == 0) c.drawText(if (db == 0f) "0" else "−${(-db).toInt()}", right + 6f * d, y + tickText.textSize * 0.35f, tickText)
            db -= step
        }
        for (f in FREQS) {
            if (f > fMax) break
            val x = xOf(f)
            c.drawLine(x, top, x, bottom, grid)
            c.drawText(Fmt.freq(f), x, height - pad, freqText)
        }

        val frame = MeterModel.spectrum ?: return
        val n = frame.db.size
        if (n == 0) return
        if (disp.size != n || lastType != frame.type) {
            disp = frame.db.copyOf(); peak = frame.db.copyOf(); peakAt = LongArray(n); lastType = frame.type
        }
        // 부드럽게: 상승은 빠르게, 하강은 조금 천천히 (데이터 30Hz → 화면 60Hz)
        val dt = frameDt
        val upA = 1f - kotlin.math.exp(-dt / 0.02f)
        val downA = 1f - kotlin.math.exp(-dt / 0.08f)
        var moving = false
        val holdMs = Prefs.peakHoldMs[Prefs.specPeakIdx.coerceIn(0, 5)]
        val now = System.nanoTime() / 1_000_000
        for (k in 0 until n) {
            val t = frame.db[k]
            val dd = t - disp[k]
            if (kotlin.math.abs(dd) > 0.05f) { disp[k] += dd * (if (dd > 0) upA else downA); moving = true } else disp[k] = t
            if (disp[k] >= peak[k]) { peak[k] = disp[k]; peakAt[k] = now }
            else if (holdMs != Long.MAX_VALUE && now - peakAt[k] > holdMs) { peak[k] = max(disp[k], peak[k] - 30f * dt); moving = true }
        }
        animating = moving

        c.save()
        c.clipRect(left, top, right, bottom)
        if (frame.type == 0) {
            // 점들의 x 좌표는 크기/범위가 바뀔 때만 다시 계산
            val key = right * 31f + frame.fMax + n
            if (xs.size != n || xsKey != key) {
                xsKey = key
                val ratio = (frame.fMax / frame.fMin).toDouble()
                xs = FloatArray(n) { k -> xOf(frame.fMin * Math.pow(ratio, k.toDouble() / (n - 1)).toFloat()) }
            }
            path.reset(); fillPath.reset()
            for (k in 0 until n) {
                val x = xs[k]; val y = yOf(disp[k])
                if (k == 0) { path.moveTo(x, y); fillPath.moveTo(x, bottom); fillPath.lineTo(x, y) } else { path.lineTo(x, y); fillPath.lineTo(x, y) }
            }
            fillPath.lineTo(right, bottom); fillPath.close()
            c.drawPath(fillPath, area)
            c.drawPath(path, line)
            if (Prefs.specShowPeak) {
                path.reset()
                for (k in 0 until n) {
                    if (k == 0) path.moveTo(xs[k], yOf(peak[k])) else path.lineTo(xs[k], yOf(peak[k]))
                }
                c.drawPath(path, peakLine)
            }
        } else {
            val centers = frame.centers ?: return
            val half = when (frame.type) { 1 -> 1.122f; 2 -> 1.414f; else -> 1.12f }
            for (k in 0 until n) {
                val x0 = xOf(centers[k] / half) + 1.5f * d
                val x1 = xOf(centers[k] * half) - 1.5f * d
                r.set(x0, yOf(disp[k]), max(x0 + 1f, x1), bottom); c.drawRect(r, bar)
                if (Prefs.specShowPeak) { val py = yOf(peak[k]); c.drawLine(x0, py, x1, py, line) }
            }
        }
        c.restore()
    }

    companion object {
        private val FREQS = floatArrayOf(40f, 100f, 200f, 400f, 600f, 1000f, 2000f, 4000f, 6000f, 10000f)
    }
}
