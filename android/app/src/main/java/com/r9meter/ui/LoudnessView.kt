package com.r9meter.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.r9meter.model.MeterModel

/**
 * Loudness 패널 (Insight 매뉴얼의 A~H 측정값).
 *  compact = true : 막대 없이 수치만 (Insight의 minimized view)
 *  compact = false: Momentary / Short-term / Integrated 막대 + LRA 막대 + 수치
 */
class LoudnessView(ctx: Context, private val compact: Boolean = false) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val bg = Paints.fill(Col.PANEL)
    private val trough = Paints.fill(0xFF0B0D11.toInt())
    private val barFill = Paints.fill(Col.MOMENTARY)
    private val tolFill = Paints.fill(0x33FF5252)
    private val lraPaint = Paints.fill(Col.TEXT)
    private val tick = Paints.stroke(Col.GRID, 1f * d)
    private val tickText = Paints.text(Col.DIM, 12f * d, align = Paint.Align.RIGHT)
    private val barLabel = Paints.text(Col.DIM, 13f * d, align = Paint.Align.CENTER)
    private val targetLine = Paints.dashed(Col.RED, 2f * d)
    private val labelPaint = Paints.text(Col.DIM, (if (compact) 11f else 14f) * d)
    private val bigValue = Paints.text(Col.TEXT, (if (compact) 30f else 46f) * d, bold = true)
    private val smallValue = Paints.text(Col.TEXT, (if (compact) 21f else 30f) * d, bold = true)
    private val unitPaint = Paints.text(Col.DIM, (if (compact) 10f else 13f) * d)
    private val r = RectF()

    override fun onDraw(c: Canvas) {
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bg)
        val L = MeterModel.loudness
        val st = MeterModel.state
        val scale = LoudScale(Prefs.loudRange, Prefs.loudScale == 1, st.loudnessTarget)
        val pad = 12f * d

        val readTop = if (compact) pad else height * 0.60f
        if (!compact) drawBars(c, scale, pad, readTop - pad)

        // ---- 수치 ----
        val unit = if (scale.relative) "LU" else MeterModel.unit
        val dia = if (st.gate == "dialogue") " (DIA)" else ""
        val colW = (width - pad * 2) / 2f
        val rowH = (height - readTop - pad) / 3f
        val overTarget = { v: Float -> v.isValid() && v > st.loudnessTarget }

        data class Item(val label: String, val value: String, val unit: String, val color: Int, val big: Boolean)
        val items = listOf(
            Item("Short-term", scale.label(L.shortTerm), unit, if (overTarget(L.shortTerm)) Col.YELLOW else Col.SHORT, true),
            Item("Integrated$dia", scale.label(L.integrated), unit,
                if (L.integrated.isValid() && L.integrated > st.loudnessTarget + st.tolerance) Col.RED else Col.INTEGRATED, true),
            Item("Momentary", scale.label(L.momentary), unit, if (overTarget(L.momentary)) Col.YELLOW else Col.MOMENTARY, false),
            Item("Momentary Max", scale.label(L.momentaryMax), unit, if (overTarget(L.momentaryMax)) Col.YELLOW else Col.TEXT, false),
            Item("LRA$dia", Fmt.lufs(L.lra), "LU",
                if (L.lra.isValid() && (L.lra < st.lraMin || L.lra > st.lraMax)) Col.RED else Col.TEXT, false),
            Item("True Peak Max", Fmt.lufs(L.truePeakMax), "dBTP",
                if (L.truePeakMax.isValid() && L.truePeakMax > st.peakTarget) Col.RED else Col.TEXT, false),
        )
        items.forEachIndexed { idx, it ->
            val x = pad + (idx % 2) * colW
            val y = readTop + (idx / 2) * rowH
            c.drawText(it.label, x, y + labelPaint.textSize, labelPaint)
            val vp = if (it.big) bigValue else smallValue
            vp.color = it.color
            val baseline = y + labelPaint.textSize + vp.textSize * 1.0f
            c.drawText(it.value, x, baseline, vp)
            c.drawText(it.unit, x + vp.measureText(it.value) + 6f * d, baseline, unitPaint)
        }

        // 상태 표시: 일시정지 / 측정 대기
        if (L.paused || st.paused || !st.measuring) {
            labelPaint.color = Col.YELLOW
            val msg = if (L.paused || st.paused) "PAUSED" else "트랜스포트 정지 — 측정 대기"
            c.drawText(msg, width - pad - labelPaint.measureText(msg), readTop - 4f * d + if (compact) labelPaint.textSize + 4f * d else 0f, labelPaint)
            labelPaint.color = Col.DIM
        }
    }

    private fun drawBars(c: Canvas, scale: LoudScale, top0: Float, bottom0: Float) {
        val L = MeterModel.loudness
        val st = MeterModel.state
        val scaleW = 40f * d
        val labelH = 22f * d
        val top = top0 + 8f * d
        val bottom = bottom0 - labelH
        val left = top0 + scaleW
        val right = width - top0
        fun yOf(v: Float) = bottom - scale.frac(v) * (bottom - top)

        for ((v, label) in scale.ticks()) {
            val y = yOf(v)
            c.drawLine(left, y, right, y, tick)
            c.drawText(label, left - 6f * d, y + tickText.textSize * 0.35f, tickText)
        }

        val gap = 18f * d
        val barW = (right - left - gap * 2) / 3f
        val bars = listOf(
            Triple("M", L.momentary, if (L.momentary.isValid() && L.momentary > st.loudnessTarget) Col.YELLOW else Col.MOMENTARY),
            Triple("S", L.shortTerm, if (L.shortTerm.isValid() && L.shortTerm > st.loudnessTarget) Col.YELLOW else Col.SHORT),
            Triple("I", L.integrated, if (L.integrated.isValid() && L.integrated > st.loudnessTarget + st.tolerance) Col.RED else Col.INTEGRATED),
        )
        bars.forEachIndexed { k, (name, v, color) ->
            val x0 = left + k * (barW + gap)
            val x1 = x0 + barW
            r.set(x0, top, x1, bottom); c.drawRect(r, trough)
            if (k == 2) { // Integrated: 허용오차 대역
                r.set(x0, yOf(st.loudnessTarget + st.tolerance), x1, yOf(st.loudnessTarget - st.tolerance)); c.drawRect(r, tolFill)
            }
            if (v.isValid()) {
                barFill.color = color
                r.set(x0, yOf(v), x1, bottom); c.drawRect(r, barFill)
            }
            if (k == 2 && L.lraLow.isValid() && L.lraHigh.isValid()) { // LRA: I 막대 왼쪽 흰 막대
                r.set(x0 - 7f * d, yOf(L.lraHigh), x0 - 3f * d, yOf(L.lraLow)); c.drawRect(r, lraPaint)
            }
            c.drawText(name, (x0 + x1) / 2, bottom + labelH * 0.8f, barLabel)
        }
        val ty = yOf(st.loudnessTarget)
        c.drawLine(left, ty, right, ty, targetLine)
    }
}
