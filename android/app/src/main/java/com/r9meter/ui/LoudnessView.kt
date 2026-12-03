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
 * Loudness 패널 (Insight 2 레이아웃).
 *  compact=false: Short Term / Integrated / Momentary 막대 + 큰 숫자 + LRA / True Peak + 타깃 프리셋
 *  compact=true : 막대 없이 숫자만 (Insight의 minimized view)
 */
class LoudnessView(ctx: Context, private val compact: Boolean, private val onPresetClick: () -> Unit, private val onOptions: () -> Unit) : MeterView(ctx) {
    override val title = "Loudness"

    private val bg = Paints.fill(Col.PANEL)
    private val fillPaint = Paints.fill(Col.GREEN)
    private val tick = Paints.text(Col.TICK, 11f * d)
    private val barLabel = Paints.text(Col.TEXT, 13f * d, Paints.bold, Paint.Align.CENTER)
    private val big = Paints.text(Col.TEXT, (if (compact) 34f else 46f) * d, Paints.light, Paint.Align.RIGHT)
    private val unit = Paints.text(Col.DIM, 12f * d)
    private val small = Paints.text(Col.TEXT, 20f * d, Paints.light)
    private val smallLabel = Paints.text(Col.TEXT, 13f * d, Paints.bold, Paint.Align.RIGHT)
    private val colLabel = Paints.text(Col.TEXT, 12f * d, Paints.bold, Paint.Align.CENTER)
    private val boxStroke = Paints.stroke(0xFF4A505A.toInt(), 1f * d)
    private val boxText = Paints.text(Col.TEXT, 14f * d)
    private val sep = Paints.stroke(Col.GRID, 1f * d)
    private val dot = Paints.fill(Col.TEXT)
    private val lraPaint = Paints.fill(Col.TEXT)
    private val warn = Paints.text(Col.YELLOW, 12f * d, Paints.bold, Paint.Align.RIGHT)
    private val r = RectF()
    private val presetBox = RectF()

    private val sS = Smoother(); private val sI = Smoother(); private val sM = Smoother()
    private val tS = CachedText(Fmt::lufs); private val tI = CachedText(Fmt::lufs); private val tM = CachedText(Fmt::lufs)
    private val tLra = CachedText(Fmt::lufs); private val tTp = CachedText(Fmt::lufs)
    private var scale: LoudScale? = null
    private var lastSeq = -1L
    private var lastState: PluginState? = null
    private var animating = false
    private var fitW = -1f

    override fun needsRedraw(): Boolean {
        val changed = MeterModel.loudnessSeq != lastSeq || MeterModel.state !== lastState || layoutOrPrefsChanged()
        return changed || animating
    }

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
        if (sc == null || sc.range != Prefs.loudRange || sc.relative != rel || sc.target != st.loudnessTarget) {
            sc = LoudScale(Prefs.loudRange, rel, st.loudnessTarget)
            scale = sc
        }

        val dt = frameDt
        animating = sS.step(L.shortTerm, dt) or sI.step(L.integrated, dt) or sM.step(L.momentary, dt)

        c.drawColor(Col.PANEL)
        val pad = 10f * d
        val w = width.toFloat()
        val h = height.toFloat()

        // 아래쪽: 타깃 프리셋 상자
        val boxH = (if (compact) 28f else 34f) * d
        val boxW = minOf(w - pad * 2, 260f * d)
        presetBox.set((w - boxW) / 2, h - pad - boxH, (w + boxW) / 2, h - pad)
        c.drawLine(pad, presetBox.top - 8f * d, w - pad, presetBox.top - 8f * d, sep)
        c.drawRoundRect(presetBox, 4f * d, 4f * d, boxStroke)
        boxText.fitTextSize("≡  ${MeterModel.presetName}", presetBox.width() - 40f * d, 14f * d, 9f * d)
        c.drawText("≡  ${MeterModel.presetName}", presetBox.left + 12f * d, presetBox.centerY() + boxText.textSize * 0.35f, boxText)
        c.drawText("▾", presetBox.right - 22f * d, presetBox.centerY() + boxText.textSize * 0.35f, boxText)

        val colW = w / 3f
        // 칸 너비에 맞춰 글자 크기 자동 조절 (작은 칸에서 숫자가 겹치지 않게)
        if (fitW != w) {
            fitW = w
            unit.textSize = 11f * d
            big.fitTextSize("−88.8", colW - unit.measureText("LUFS") - 14f * d, (if (compact) 34f else 44f) * d, 14f * d)
            val half = w / 2f
            smallLabel.fitTextSize("True Peak", half * 0.42f, 13f * d, 8f * d)
            small.fitTextSize("−88.8", half * 0.32f, 20f * d, 9f * d)
            colLabel.fitTextSize("Short Term", colW - 6f * d, 12f * d, 8f * d)
            barLabel.textSize = colLabel.textSize
        }
        val bottomRowY = presetBox.top - 14f * d          // LRA / True Peak 줄 기준선
        val numbersBase = bottomRowY - small.textSize - 12f * d // 큰 숫자 기준선
        val cx = floatArrayOf(colW * 0.5f, colW * 1.5f, colW * 2.5f)

        if (!compact) {
            drawBars(c, sc, st, L, pad, numbersBase - big.textSize - 26f * d, cx, colW)
        } else {
            for (k in 0..2) c.drawText(arrayOf("Short Term", "Integrated", "Momentary")[k], cx[k], numbersBase - big.textSize - 6f * d, colLabel)
        }

        // 큰 숫자: Short Term / Integrated / Momentary Max
        val unitStr = if (sc.relative) "LU" else MeterModel.unit
        val over = { v: Float -> v.isValid() && v > st.loudnessTarget }
        drawBig(c, if (sc.relative) Fmt.signed(L.shortTerm - st.loudnessTarget) else tS.get(L.shortTerm), unitStr, cx[0], numbersBase,
            if (over(L.shortTerm)) Col.YELLOW else Col.TEXT, null)
        drawBig(c, if (sc.relative) Fmt.signed(L.integrated - st.loudnessTarget) else tI.get(L.integrated), unitStr, cx[1], numbersBase,
            if (L.integrated.isValid() && L.integrated > st.loudnessTarget + st.tolerance) Col.RED else Col.TEXT,
            if (st.gate == "dialogue") "DIA" else null)
        drawBig(c, if (sc.relative) Fmt.signed(L.momentaryMax - st.loudnessTarget) else tM.get(L.momentaryMax), unitStr, cx[2], numbersBase,
            if (over(L.momentaryMax)) Col.YELLOW else Col.TEXT, "Max")

        // LRA / True Peak
        val lraBad = L.lra.isValid() && (L.lra < st.lraMin || L.lra > st.lraMax)
        val tpBad = L.truePeakMax.isValid() && L.truePeakMax > st.peakTarget
        drawSmall(c, if (st.gate == "dialogue") "LRA (DIA)" else "LRA", tLra.get(L.lra), "LU", w * 0.24f, bottomRowY, if (lraBad) Col.RED else Col.TEXT)
        drawSmall(c, "True Peak", tTp.get(L.truePeakMax), "dB", w * 0.72f, bottomRowY, if (tpBad) Col.RED else Col.TEXT)

        if (L.paused || st.paused || !st.measuring) {
            c.drawText(if (L.paused || st.paused) "PAUSED" else "정지 — 재생하면 측정", w - pad, pad + warn.textSize, warn)
        }
    }

    private fun drawBig(c: Canvas, value: String, u: String, centerX: Float, base: Float, color: Int, tag: String?) {
        big.color = color
        val vw = big.measureText(value)
        val uw = unit.measureText(u)
        val x = centerX + (vw - uw) / 2f - 3f * d
        c.drawText(value, x, base, big)
        if (tag != null) c.drawText(tag, x + 6f * d, base - unit.textSize * 1.25f, unit)
        c.drawText(u, x + 6f * d, base, unit)
    }

    private fun drawSmall(c: Canvas, label: String, value: String, u: String, x: Float, base: Float, color: Int) {
        c.drawText(label, x - 6f * d, base, smallLabel)
        small.color = color
        c.drawText(value, x, base, small)
        c.drawText(u, x + 4f * d + small.measureText(value), base, unit)
    }

    private fun drawBars(c: Canvas, sc: LoudScale, st: PluginState, L: LoudnessFrame, pad: Float, bottomLimit: Float, cx: FloatArray, colW: Float) {
        val top = pad + 6f * d
        val labelH = 20f * d
        val bottom = bottomLimit - labelH
        if (bottom - top < 40f * d) return
        val barW = minOf(colW * 0.32f, 64f * d)
        fun yOf(v: Float) = bottom - sc.frac(v) * (bottom - top)
        val ty = yOf(st.loudnessTarget)
        val names = arrayOf("Short Term", "Integrated", "Momentary")
        val values = floatArrayOf(sS.value, sI.value, sM.value)
        for (k in 0..2) {
            val x0 = cx[k] - barW * 0.75f
            val x1 = x0 + barW
            fillPaint.color = if (k == 1) Col.TROUGH_RED else Col.TROUGH_YELLOW
            r.set(x0, top, x1, bottom); c.drawRect(r, fillPaint)
            val v = values[k]
            if (v.isValid() && v > sc.lo) {
                val limit = if (k == 1) st.loudnessTarget + st.tolerance else st.loudnessTarget
                val vy = yOf(v)
                val ly = yOf(limit)
                fillPaint.color = Col.GREEN
                r.set(x0, maxOf(vy, ly), x1, bottom); c.drawRect(r, fillPaint)
                if (vy < ly) { // 타깃 초과분
                    fillPaint.color = if (k == 1) Col.RED else Col.YELLOW
                    r.set(x0, vy, x1, ly); c.drawRect(r, fillPaint)
                }
            }
            if (k == 1) {
                c.drawCircle(x0 - 5f * d, ty, 2.5f * d, dot) // 타깃 표시
                if (L.lraLow.isValid() && L.lraHigh.isValid()) { // LRA 막대
                    r.set(x0 + 2f * d, yOf(L.lraHigh), x0 + 5f * d, yOf(L.lraLow)); c.drawRect(r, lraPaint)
                }
            }
            for ((tv, label) in sc.ticks) c.drawText(label, x1 + 8f * d, yOf(tv) + tick.textSize * 0.35f, tick)
            c.drawText(names[k], cx[k], bottom + labelH * 0.85f, barLabel)
        }
    }
}
