package com.r9meter.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import com.r9meter.model.MeterModel
import com.r9meter.model.PluginState
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Loudness History (Insight 2 스타일): I(타깃 이하 초록 / 초과 빨강) · S(흰색) · M(회색), 타깃 회색 점선.
 *  Y축 +5..−60 dB, 오른쪽 5 dB 눈금.
 *  - 핀치: 시간축 확대/축소 · 길게 누르고 이동: 그 시점 수치 · 더블탭: 확대 초기화
 *  - 새 히스토리 점(10Hz)이 오거나 조작할 때만 다시 그림
 */
class HistoryView(ctx: Context, private val onOptions: () -> Unit) : MeterView(ctx) {
    override val title = "History"
    private val plotBg = Paints.fill(Col.PLOT)
    private val grid = Paints.stroke(Col.GRID, 1f * d)
    private val tickText = Paints.text(Col.TICK, 11f * d)
    private val timeText = Paints.text(Col.TICK, 11f * d, align = Paint.Align.CENTER)
    private val target = Paints.dashed(0xFFB5B7BA.toInt(), 1.5f * d)
    private val mPaint = Paints.stroke(Col.HIST_M, 1.2f * d)
    private val sPaint = Paints.stroke(Col.TEXT, 1.6f * d)
    private val iPaint = Paints.stroke(Col.GREEN, 2.4f * d)
    private val overPaint = Paints.stroke(Col.RED, 2.4f * d)
    private val cursorLine = Paints.stroke(Col.TEXT, 1f * d)
    private val cursorBox = Paints.fill(0xE8181B21.toInt())
    private val cursorText = Paints.text(Col.TEXT, 12.5f * d, Paints.bold)
    private val minorGrid = Paints.stroke(Col.GUIDE, 1f * d)
    private val pathA = Path()
    private val pathB = Path()
    private val r = RectF()

    private val yLo = -60f
    private val yHi = 5f
    private var windowSec: Double? = null
    private var cursorX: Float? = null
    private var dirty = true
    private var lastSize = -1
    private var lastState: PluginState? = null

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(det: ScaleGestureDetector): Boolean {
            val cur = windowSec ?: autoWindow()
            windowSec = (cur / det.scaleFactor).coerceIn(5.0, max(5.0, totalSeconds()))
            dirty = true
            return true
        }
    })
    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onDoubleTap(e: MotionEvent): Boolean { windowSec = null; dirty = true; return true }
        override fun onLongPress(e: MotionEvent) {
            cursorX = e.x; dirty = true
            parent?.requestDisallowInterceptTouchEvent(true)
        }
    })

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.pointerCount >= 2) parent?.requestDisallowInterceptTouchEvent(true)
        scaleDetector.onTouchEvent(e)
        gestures.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (cursorX != null) { cursorX = e.x; dirty = true }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (cursorX != null) dirty = true
                cursorX = null
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    override fun showOptions() = onOptions()
    override fun needsRedraw() = dirty || MeterModel.history.size != lastSize || MeterModel.state !== lastState || layoutOrPrefsChanged()

    private fun totalSeconds() = MeterModel.history.size * MeterModel.HOP_SECONDS
    private fun autoWindow() = totalSeconds().coerceIn(30.0, 600.0)

    override fun onDraw(c: Canvas) {
        dirty = false
        lastSize = MeterModel.history.size
        val st = MeterModel.state
        lastState = st
        c.drawColor(Col.PANEL)
        val pad = 8f * d
        val left = pad
        val right = width - pad - 30f * d
        val top = pad
        val bottom = height - pad - timeText.textSize - 6f * d
        r.set(left, top, right, bottom); c.drawRect(r, plotBg)

        fun yOf(v: Float) = bottom - ((v - yLo) / (yHi - yLo)).coerceIn(0f, 1f) * (bottom - top)

        var v = yHi
        val labelEvery = if (bottom - top < 110f * d) 4 else if (bottom - top < 200f * d) 2 else 1
        var idx = 0
        while (v >= yLo) {
            val y = yOf(v)
            val major = idx % labelEvery == 0
            c.drawLine(left, y, right, y, if (major) grid else minorGrid)
            if (major) c.drawText(Fmt.neg(v.toInt()), right + 6f * d, y + tickText.textSize * 0.35f, tickText)
            v -= 5f; idx++
        }
        val ty = yOf(st.loudnessTarget)

        val win = windowSec ?: autoWindow()
        val hop = MeterModel.HOP_SECONDS
        val plotW = right - left
        val span = win / hop

        MeterModel.history.read { m, s, i, size ->
            val startIdx = size - span
            val idxPerPx = span / plotW

            // 시간 눈금 (초 단위, 길면 분:초)
            val tStep = niceStep(win / 6.0)
            val tEnd = size * hop
            var t = kotlin.math.ceil(max(0.0, tEnd - win) / tStep) * tStep
            while (t <= tEnd + 1e-6) {
                val x = left + ((t / hop - startIdx) / span * plotW).toFloat()
                if (x in left..right) {
                    c.drawLine(x, top, x, bottom, grid)
                    val label = if (win <= 180) String.format(Locale.US, if (tStep < 1) "%.1f" else "%.0f", t) else Fmt.time(t)
                    c.drawText(label, x, height - pad, timeText)
                }
                t += tStep
            }

            c.save()
            c.clipRect(left, top, right, bottom)
            fun trace(arr: FloatArray, normal: Paint, limit: Float, peak: Boolean) {
                pathA.reset(); pathB.reset()
                var prevX = 0f; var prevY = 0f; var havePrev = false
                var px = 0
                val wpx = plotW.toInt()
                while (px <= wpx) {
                    val a = (startIdx + px * idxPerPx).toInt()
                    val b = (startIdx + (px + 1) * idxPerPx).toInt().coerceAtLeast(a + 1)
                    var value = Float.NaN
                    var k = max(0, a)
                    val end = min(size, b)
                    while (k < end) {
                        val x = arr[k]
                        if (x.isValid() && (value.isNaN() || (peak && x > value))) value = x
                        if (!peak && value.isValid()) break
                        k++
                    }
                    if (value.isValid()) {
                        val x = left + px; val y = yOf(value)
                        if (havePrev) {
                            val p = if (!limit.isNaN() && value > limit) pathB else pathA
                            p.moveTo(prevX, prevY); p.lineTo(x, y)
                        }
                        prevX = x; prevY = y; havePrev = true
                    } else havePrev = false
                    px++
                }
                c.drawPath(pathA, normal)
                c.drawPath(pathB, overPaint)
            }
            if (Prefs.showM) trace(m, mPaint, Float.NaN, true)
            if (Prefs.showS) trace(s, sPaint, Float.NaN, false)
            if (Prefs.showI) trace(i, iPaint, st.loudnessTarget + st.tolerance, false)
            c.restore()
            c.drawLine(left, ty, right, ty, target)

            val cx = cursorX
            if (cx != null && cx in left..right && size > 0) {
                c.drawLine(cx, top, cx, bottom, cursorLine)
                val k = (startIdx + (cx - left) * idxPerPx).toInt().coerceIn(0, size - 1)
                // Insight 커서: 시간 + M/S/I 값 (색으로 구분)
                val tTxt = Fmt.time((k + 1) * hop)
                val mTxt = "M ${Fmt.lufs(m[k])}"; val sTxt = "S ${Fmt.lufs(s[k])}"; val iTxt = "I ${Fmt.lufs(i[k])}"
                val sp = 10f * d
                val w = cursorText.measureText(tTxt) + cursorText.measureText(mTxt) + cursorText.measureText(sTxt) +
                    cursorText.measureText(iTxt) + sp * 3 + 16f * d
                val bx = (cx - w / 2).coerceIn(left, max(left, right - w))
                r.set(bx, top + 4f * d, bx + w, top + 8f * d + cursorText.textSize * 1.4f)
                c.drawRoundRect(r, 6f * d, 6f * d, cursorBox)
                val by = top + 6f * d + cursorText.textSize * 1.1f
                var tx = bx + 8f * d
                cursorText.color = Col.DIM; c.drawText(tTxt, tx, by, cursorText); tx += cursorText.measureText(tTxt) + sp
                cursorText.color = 0xFFA5A8AC.toInt(); c.drawText(mTxt, tx, by, cursorText); tx += cursorText.measureText(mTxt) + sp
                cursorText.color = Col.TEXT; c.drawText(sTxt, tx, by, cursorText); tx += cursorText.measureText(sTxt) + sp
                cursorText.color = if (i[k].isValid() && i[k] > st.loudnessTarget + st.tolerance) Col.RED else Col.GREEN
                c.drawText(iTxt, tx, by, cursorText)
            }
        }
    }

    private fun niceStep(raw: Double): Double {
        val steps = doubleArrayOf(0.5, 1.0, 2.0, 5.0, 10.0, 15.0, 30.0, 60.0, 120.0, 300.0, 600.0, 900.0, 1800.0, 3600.0)
        return steps.firstOrNull { it >= raw } ?: 3600.0
    }
}
