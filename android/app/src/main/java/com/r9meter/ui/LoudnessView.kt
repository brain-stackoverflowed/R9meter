package com.r9meter.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import com.r9meter.model.LoudnessFrame
import com.r9meter.model.MeterModel
import com.r9meter.model.PluginState

/**
 * Loudness 패널 (Insight 2와 같은 구성).
 * 패널 높이에 따라 자동으로:
 *  - 충분히 높으면: Short Term / Integrated / Momentary 세로 막대 + 숫자 (maximized view)
 *  - 낮으면: 막대 없이 숫자만, 세로 가운데 정렬 (minimized view)
 * 숫자 색: 타깃 이하 초록, 초과 시 S·Max 노랑 / Integrated 빨강 (Insight 규칙)
 */
class LoudnessView(ctx: Context, private val onPresetClick: () -> Unit, private val onOptions: () -> Unit) : MeterView(ctx) {
    override val title = "Loudness"

    private val fillPaint = Paints.fill(Col.GREEN)
    private val tick = Paints.text(Col.TICK, 10.5f * d, align = Paint.Align.RIGHT)  // 축 숫자 오른쪽 정렬
    private val rule = Paints.stroke(Col.TICK, 1f * d)
    private val barLabel = Paints.text(Col.DIM, 11.5f * d, Paints.bold, Paint.Align.CENTER)
    private val big = Paints.text(Col.GREEN, 40f * d, Paints.light, Paint.Align.RIGHT)
    private val unit = Paints.text(Col.DIM, 10.5f * d)
    private val small = Paints.text(Col.TEXT, 18f * d, Paints.light)
    private val smallLabel = Paints.text(Col.DIM, 11.5f * d, Paints.bold, Paint.Align.RIGHT)
    private val boxStroke = Paints.stroke(0xFF4A4D52.toInt(), 1f * d)
    private val boxText = Paints.text(Col.TEXT, 13f * d)
    private val sep = Paints.stroke(Col.GRID, 1f * d)
    private val targetLine = Paints.dashed(Col.TEXT, 1.2f * d)
    private val bracket = Paints.stroke(Col.TEXT, 1.6f * d)
    private val lraText = Paints.text(Col.DIM, 9.5f * d, Paints.bold, Paint.Align.CENTER)
    private val warn = Paints.text(Col.YELLOW, 11f * d, Paints.bold, Paint.Align.RIGHT)
    private val r = RectF()
    private val presetBox = RectF()

    private val sS = Smoother(); private val sI = Smoother(); private val sM = Smoother()
    private val tS = CachedText(Fmt::lufs); private val tI = CachedText(Fmt::lufs); private val tM = CachedText(Fmt::lufs)
    private val tLra = CachedText(Fmt::lufs); private val tTp = CachedText(Fmt::lufs)
    private var scale: DbScale? = null
    private var lastSeq = -1L
    private var lastState: PluginState? = null
    private var animating = false
    private var fitW = -1f
    private val cx = FloatArray(3)
    private val values = FloatArray(3)

    override fun needsRedraw(): Boolean =
        MeterModel.loudnessSeq != lastSeq || MeterModel.state !== lastState || layoutOrPrefsChanged() || animating

    override fun showOptions() = onOptions()

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_DOWN) return presetBox.contains(e.x, e.y)
        if (e.action == MotionEvent.ACTION_UP && presetBox.contains(e.x, e.y)) { onPresetClick(); return true }
        return false
    }

    override fun onDraw(c: Canvas) {
        lastSeq = MeterModel.loudnessSeq
        val st = MeterModel.state
        lastState = st
        val L = MeterModel.loudness
        val rel = Prefs.loudScale == 1
        var sc = scale
        if (sc == null || sc.kind != Prefs.loudRange || sc.relative != rel || sc.target != st.loudnessTarget) {
            sc = DbScale(Prefs.loudRange, rel, st.loudnessTarget, loudness = true); scale = sc
        }
        val dt = frameDt
        animating = sS.step(L.shortTerm, dt) or sI.step(L.integrated, dt) or sM.step(L.momentary, dt)

        c.drawColor(Col.PANEL)
        val pad = 10f * d
        val w = width.toFloat()
        val h = height.toFloat()
        val colW = w / 3f
        cx[0] = colW * 0.5f; cx[1] = colW * 1.5f; cx[2] = colW * 2.5f

        if (fitW != w) {
            fitW = w
            big.fitTextSize("−88.8", colW - unit.measureText("LUFS") - 12f * d, 42f * d, 14f * d)
            smallLabel.fitTextSize("True Peak", w * 0.2f, 11.5f * d, 8f * d)
            small.fitTextSize("−88.8", w * 0.16f, 18f * d, 9f * d)
            barLabel.fitTextSize("Short Term", colW - 8f * d, 11.5f * d, 8f * d)
        }

        // 아래에서 위로 쌓는 높이
        // 타깃 프리셋 버튼은 큰 패널에서만 (작은·중간은 숫자 위주)
        val showPreset = isLarge
        val boxH = if (showPreset) 30f * d else 0f
        val numbersBlock = barLabel.textSize + 6f * d + big.textSize + 10f * d + small.textSize +
            (if (showPreset) 12f * d + 10f * d + boxH else 4f * d)
        val tall = h - pad * 2 - numbersBlock >= 170f * d
        val blockTop = if (tall) h - pad - numbersBlock else (h - numbersBlock) / 2f

        // 막대 (maximized view)
        if (tall) drawBars(c, sc, st, L, pad, blockTop - 4f * d)

        var y = blockTop + barLabel.textSize
        val names = if (isSmall) arrayOf("S", "I", "M Max") else arrayOf("Short Term", "Integrated", "Momentary")
        for (k in 0..2) c.drawText(names[k], cx[k], y, barLabel)
        y += 6f * d + big.textSize
        val unitStr = if (sc.relative) "LU" else MeterModel.unit
        val sOver = L.shortTerm.isValid() && L.shortTerm > st.loudnessTarget
        val iOver = L.integrated.isValid() && L.integrated > st.loudnessTarget + st.tolerance
        val mOver = L.momentaryMax.isValid() && L.momentaryMax > st.loudnessTarget
        drawBig(c, if (rel) Fmt.signed(L.shortTerm - st.loudnessTarget) else tS.get(L.shortTerm), unitStr, cx[0], y, if (sOver) Col.YELLOW else Col.GREEN, null)
        drawBig(c, if (rel) Fmt.signed(L.integrated - st.loudnessTarget) else tI.get(L.integrated), unitStr, cx[1], y, if (iOver) Col.RED else Col.GREEN,
            if (st.gate == "dialogue") "DIA" else null)
        drawBig(c, if (rel) Fmt.signed(L.momentaryMax - st.loudnessTarget) else tM.get(L.momentaryMax), unitStr, cx[2], y, if (mOver) Col.YELLOW else Col.GREEN, "Max")

        y += 10f * d + small.textSize
        val lraBad = L.lra.isValid() && (L.lra < st.lraMin || L.lra > st.lraMax)
        val tpBad = L.truePeakMax.isValid() && L.truePeakMax > st.peakTarget
        drawSmall(c, if (st.gate == "dialogue") "LRA (DIA)" else "LRA", tLra.get(L.lra), "LU", w * 0.27f, y, if (lraBad) Col.RED else Col.TEXT)
        drawSmall(c, "True Peak", tTp.get(L.truePeakMax), "dB", w * 0.70f, y, if (tpBad) Col.RED else Col.TEXT)

        if (!showPreset) { presetBox.setEmpty() } else {
        y += 12f * d
        c.drawLine(pad, y, w - pad, y, sep)
        y += 10f * d
        val boxW = minOf(w - pad * 2, 240f * d)
        presetBox.set((w - boxW) / 2, y, (w + boxW) / 2, y + boxH)
        c.drawRoundRect(presetBox, 3f * d, 3f * d, boxStroke)
        boxText.fitTextSize("≡   ${MeterModel.presetName}", boxW - 40f * d, 13f * d, 9f * d)
        c.drawText("≡   ${MeterModel.presetName}", presetBox.left + 12f * d, presetBox.centerY() + boxText.textSize * 0.35f, boxText)
        c.drawText("▾", presetBox.right - 20f * d, presetBox.centerY() + boxText.textSize * 0.35f, boxText)
        }

        if (L.paused || st.paused || !st.measuring)
            c.drawText(if (L.paused || st.paused) "PAUSED" else "정지 — 측정 멈춤", w - pad, pad + warn.textSize, warn)
    }

    private fun drawBig(c: Canvas, value: String, u: String, centerX: Float, base: Float, color: Int, tag: String?) {
        big.color = color
        val vw = big.measureText(value)
        val uw = unit.measureText(u)
        val x = centerX + (vw - uw) / 2f - 3f * d
        c.drawText(value, x, base, big)
        if (tag != null) c.drawText(tag, x + 4f * d, base - unit.textSize * 1.2f, unit)
        c.drawText(u, x + 4f * d, base, unit)
    }

    private fun drawSmall(c: Canvas, label: String, value: String, u: String, x: Float, base: Float, color: Int) {
        c.drawText(label, x - 8f * d, base, smallLabel)
        small.color = color
        c.drawText(value, x, base, small)
        c.drawText(u, x + 4f * d + small.measureText(value), base, unit)
    }

    private fun drawBars(c: Canvas, sc: DbScale, st: PluginState, L: LoudnessFrame, pad: Float, bottomLimit: Float) {
        val top = pad + 4f * d
        val bottom = bottomLimit
        val barW = minOf(width / 3f * 0.26f, 54f * d)
        fun yOf(v: Float) = bottom - sc.frac(v) * (bottom - top)
        values[0] = sS.value; values[1] = sI.value; values[2] = sM.value
        for (k in 0..2) {
            val x0 = cx[k] - barW * 0.8f
            val x1 = x0 + barW
            fillPaint.color = if (k == 1) Col.TROUGH_RED else Col.TROUGH_YELLOW
            r.set(x0, top, x1, bottom); c.drawRect(r, fillPaint)
            val v = values[k]
            if (v.isValid() && sc.frac(v) > 0f) {
                val limit = if (k == 1) st.loudnessTarget + st.tolerance else st.loudnessTarget
                val vy = yOf(v); val ly = yOf(limit)
                fillPaint.color = Col.GREEN
                r.set(x0, maxOf(vy, ly), x1, bottom); c.drawRect(r, fillPaint)
                if (vy < ly) { fillPaint.color = if (k == 1) Col.RED else Col.YELLOW; r.set(x0, vy, x1, ly); c.drawRect(r, fillPaint) }
            }
            // 타깃: 막대를 가로지르는 점선
            val tyT = yOf(st.loudnessTarget)
            c.drawLine(x0 - 3f * d, tyT, x1 + 3f * d, tyT, targetLine)
            if (k == 1 && L.lraLow.isValid() && L.lraHigh.isValid()) {
                // LRA 범위: 세로 괄호 [ + "LRA" 글자
                val bx = x0 - 7f * d
                val yH = yOf(L.lraHigh); val yL = yOf(L.lraLow)
                c.drawLine(bx, yH, bx, yL, bracket)
                c.drawLine(bx, yH, bx + 4f * d, yH, bracket)
                c.drawLine(bx, yL, bx + 4f * d, yL, bracket)
                c.save(); c.rotate(-90f, bx - 4f * d, (yH + yL) / 2)
                c.drawText("LRA", bx - 4f * d, (yH + yL) / 2, lraText)
                c.restore()
            }
            // 눈금 + 촘촘한 가이드 (자 눈금처럼 짧은 선)
            val tx = x1 + 4f * d
            for (gv in sc.guides) { val gy = yOf(gv); c.drawLine(tx, gy, tx + 3f * d, gy, rule) }
            val labelRight = tx + 9f * d + tick.measureText("−Inf")
            for ((tv, label) in sc.ticks) {
                val ty = yOf(tv)
                c.drawLine(tx, ty, tx + 6f * d, ty, rule)
                c.drawText(label, labelRight, ty + tick.textSize * 0.35f, tick)
            }
        }
    }
}
