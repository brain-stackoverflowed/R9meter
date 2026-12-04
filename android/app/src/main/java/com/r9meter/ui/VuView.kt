package com.r9meter.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.r9meter.model.MeterModel
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * 클래식 VU 미터 (MiniMeters VU와 같은 구성)
 *  - 바늘 응답: PC에서 표준 VU 탄도(300 ms에 99 %)로 계산, 화면은 프레임 사이만 보간
 *  - Cal: 0 VU = 몇 dBFS(RMS)인지 (기본 −18)
 *  - Peak 램프(노랑): 샘플 피크가 기준을 넘으면 · Clip 램프(빨강): 0 dBFS
 *  - 채널: L+R / M+S / L / R / M / S
 *  - Style 1 어두운 판 · Style 2 밝은 크림색 판
 */
class VuView(ctx: Context, private val onOptions: () -> Unit) : MeterView(ctx) {
    override val title = "VU"
    private val needle = Array(2) { Smoother(0.035f) }
    private val peaks = FloatArray(4)
    private val peakUntil = LongArray(2)
    private val clipUntil = LongArray(2)
    private var lastSeq = -1L
    private var moving = true

    private val scaleLine = Paints.stroke(0xFFAFC2D6.toInt(), 2.2f * d).apply { strokeCap = Paint.Cap.BUTT }
    private val redLine = Paints.stroke(Col.RED, 5f * d).apply { strokeCap = Paint.Cap.BUTT }
    private val tickPaint = Paints.stroke(0xFFAFC2D6.toInt(), 2f * d)
    private val numText = Paints.text(0xFFAFC2D6.toInt(), 12f * d, Paints.bold, Paint.Align.CENTER)
    private val pctText = Paints.text(0xFFAFC2D6.toInt(), 9f * d, align = Paint.Align.CENTER)
    private val dotPaint = Paints.fill(0xFFAFC2D6.toInt())
    private val needlePaint = Paints.stroke(0xFFFF8A1F.toInt(), 2.2f * d).apply { strokeCap = Paint.Cap.ROUND }
    private val face = Paints.fill(0xFF000000.toInt())
    private val label = Paints.text(Col.DIM, 12f * d, Paints.bold)
    private val lampOff = Paints.fill(0xFF2A2C30.toInt())
    private val lampPeak = Paints.fill(Col.YELLOW)
    private val lampClip = Paints.fill(Col.RED)
    private val lampText = Paints.text(Col.DIM, 9f * d, Paints.bold, Paint.Align.CENTER)
    private val r = RectF()
    private val arc = Path()

    override fun showOptions() = onOptions()
    override fun needsRedraw() = MeterModel.scope.seq != lastSeq || moving || layoutOrPrefsChanged()

    private fun channels(): IntArray = when (Prefs.vuChannels) {
        1 -> intArrayOf(2, 3); 2 -> intArrayOf(0); 3 -> intArrayOf(1); 4 -> intArrayOf(2); 5 -> intArrayOf(3); else -> intArrayOf(0, 1)
    }

    override fun onDraw(c: Canvas) {
        val sc = MeterModel.scope
        lastSeq = sc.seq
        sc.takePeaks(peaks)
        val chs = channels()
        val dt = frameDt
        val now = System.nanoTime() / 1_000_000
        val cal = Prefs.vuCal.toFloat()
        moving = false
        for (i in chs.indices) {
            val lin = sc.vu[chs[i]]
            val vu = if (lin > 1e-6f) 20f * log10(lin) - cal else -40f
            if (needle[i].step(vu.coerceIn(-40f, 6f), dt)) moving = true
            val pk = peaks[chs[i]]
            val pkDb = if (pk > 0f) 20f * log10(pk) else -120f
            if (pkDb >= Prefs.vuPeakDb) peakUntil[i] = now + 300
            if (pkDb >= -0.1f) clipUntil[i] = now + 1000
            if (now < peakUntil[i] || now < clipUntil[i]) moving = true
        }

        val light = Prefs.vuStyle == 1
        val ink = if (light) 0xFF2A2522.toInt() else 0xFFAFC2D6.toInt()
        scaleLine.color = ink; tickPaint.color = ink; numText.color = ink; pctText.color = ink; dotPaint.color = ink
        needlePaint.color = if (light) 0xFF141414.toInt() else 0xFFFF8A1F.toInt()
        face.color = if (light) 0xFFF1E4C3.toInt() else Col.PLOT
        redLine.color = Col.RED

        c.drawColor(Col.PANEL)
        val pad = 6f * d
        val w = width - pad * 2; val h = height - pad * 2
        val n = chs.size
        val side = n == 2 && h <= w * 1.2f   // 세로로 긴 패널(최대 크기)만 위아래로
        for (i in 0 until n) {
            val (x0, y0, mw, mh) = if (n == 1) arrayOf(pad, pad, w, h)
                else if (side) arrayOf(pad + i * (w / 2 + pad / 2), pad, w / 2 - pad / 2, h)
                else arrayOf(pad, pad + i * (h / 2 + pad / 2), w, h / 2 - pad / 2)
            drawMeter(c, x0, y0, mw, mh, i, NAMES[chs[i]], now)
        }
    }

    private fun drawMeter(c: Canvas, x0: Float, y0: Float, w: Float, h: Float, i: Int, name: String, now: Long) {
        r.set(x0, y0, x0 + w, y0 + h)
        c.drawRoundRect(r, Themes.radius * d, Themes.radius * d, face)
        c.save()
        c.clipRect(r)
        // 회전축은 판 아래쪽 바깥 → 위쪽 호만 보임
        val radius = min(w * 0.62f, h * 1.05f)
        val cx = x0 + w / 2
        val cy = y0 + h * 0.18f + radius
        arcCx = cx; arcCy = cy
        val maxA = Math.toRadians(44.0).toFloat()
        fun ang(vu: Float): Float { // 바늘 각도: 전압(퍼센트)에 비례 (+3 VU = 141 %)
            val p = 10f.pow(vu / 20f) / 1.4125f
            return -maxA + 2f * maxA * p.coerceIn(0f, 1.03f)
        }
        fun px(a: Float, rr: Float) = cx + sin(a) * rr
        fun py(a: Float, rr: Float) = cy - cos(a) * rr

        // 호: 0 VU까지 회색, 0~+3 빨강 굵게
        val a0 = ang(-40f); val aZero = ang(0f); val a3 = ang(3f)
        val rr = radius * 0.78f
        arcPath(a0, aZero, rr); c.drawPath(arc, scaleLine)
        arcPath(aZero, a3, rr + 2.5f * d); c.drawPath(arc, redLine)
        numText.textSize = (radius * 0.085f).coerceIn(9f * d, 15f * d)
        pctText.textSize = numText.textSize * 0.72f
        val full = isLarge   // 작은·중간 패널: 큰 눈금만, 퍼센트·글자 없음
        for ((v, lab) in if (full) MARKS else MARKS_SIMPLE) {
            val a = ang(v)
            val red = v > 0f
            tickPaint.color = if (red) Col.RED else scaleLine.color
            val inner = rr - (if (abs1(v)) 9f else 6f) * d
            c.drawLine(px(a, rr), py(a, rr), px(a, inner), py(a, inner), tickPaint)
            numText.color = if (red) Col.RED else scaleLine.color
            c.drawText(lab, px(a, rr + 12f * d), py(a, rr + 12f * d) + numText.textSize * 0.35f, numText)
        }
        // 퍼센트 눈금 (아래쪽 점) — 큰 패널에서만
        val rp = rr - 22f * d
        if (full) for (p in intArrayOf(0, 20, 40, 60, 80, 100)) {
            val a = -maxA + 2f * maxA * (p / 100f / 1.4125f)
            c.drawCircle(px(a, rp), py(a, rp), 2f * d, dotPaint)
            c.drawText("$p", px(a, rp - 11f * d), py(a, rp - 11f * d) + pctText.textSize * 0.35f, pctText)
        }
        // 바늘
        val a = ang(needle[i].value)
        c.drawLine(px(a, radius * 0.25f), py(a, radius * 0.25f), px(a, rr + 6f * d), py(a, rr + 6f * d), needlePaint)
        c.restore()

        // 채널 이름 + 램프
        label.color = if (Prefs.vuStyle == 1) 0xFF2A2522.toInt() else Col.DIM
        c.drawText(if (isLarge) "$name   VU" else name, x0 + 8f * d, y0 + h - 8f * d, label)
        val lr = 4.5f * d
        val ly = y0 + 10f * d
        val lx2 = x0 + w - 12f * d; val lx1 = lx2 - 26f * d
        c.drawCircle(lx1, ly, lr, if (now < peakUntil[i]) lampPeak else lampOff)
        c.drawCircle(lx2, ly, lr, if (now < clipUntil[i]) lampClip else lampOff)
        if (isLarge) {
            c.drawText("PEAK", lx1, ly + lr + lampText.textSize + 1f * d, lampText)
            c.drawText("CLIP", lx2, ly + lr + lampText.textSize + 1f * d, lampText)
        }
    }

    private fun abs1(v: Float) = v == 0f || v == -20f || v == -10f
    private fun arcPath(aFrom: Float, aTo: Float, rr: Float) {
        // 단순 폴리라인 (매 프레임 할당 없음)
        arc.reset()
        val steps = 24
        for (k in 0..steps) {
            val a = aFrom + (aTo - aFrom) * k / steps
            val x = arcCx + sin(a) * rr; val y = arcCy - cos(a) * rr
            if (k == 0) arc.moveTo(x, y) else arc.lineTo(x, y)
        }
    }
    private var arcCx = 0f
    private var arcCy = 0f

    companion object {
        private val NAMES = arrayOf("L", "R", "M", "S")
        private val MARKS = listOf(-20f to "20", -10f to "10", -7f to "7", -5f to "5", -4f to "4", -3f to "3", -2f to "2",
            -1f to "1", 0f to "0", 1f to "1", 2f to "2", 3f to "3")
        private val MARKS_SIMPLE = listOf(-20f to "20", -10f to "10", -5f to "5", 0f to "0", 3f to "3")
    }
}
