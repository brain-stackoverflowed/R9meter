package com.r9meter.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.r9meter.model.MeterModel
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Loudness History (M / S / I 트레이스 + 타깃 점선).
 *  - 두 손가락 핀치: 시간축 확대/축소
 *  - 길게 누르고 이동: 그 시점의 M/S/I 수치 표시 (Insight의 cursor readout)
 *  - 더블탭: 확대 초기화
 */
class HistoryView(ctx: Context, private val compact: Boolean = false) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val bg = Paints.fill(Col.PANEL)
    private val plotBg = Paints.fill(0xFF0B0D11.toInt())
    private val grid = Paints.stroke(Col.GRID, 1f * d)
    private val tickText = Paints.text(Col.DIM, (if (compact) 10f else 12f) * d, align = Paint.Align.RIGHT)
    private val timeText = Paints.text(Col.DIM, (if (compact) 10f else 12f) * d, align = Paint.Align.CENTER)
    private val target = Paints.dashed(Col.RED, 1.5f * d)
    private val mPaint = Paints.stroke(Col.MOMENTARY, 1.2f * d).apply { alpha = 170 }
    private val sPaint = Paints.stroke(Col.SHORT, 2f * d)
    private val iPaint = Paints.stroke(Col.INTEGRATED, 2.5f * d)
    private val iOver = Paints.stroke(Col.RED, 2.5f * d)
    private val cursorLine = Paints.stroke(Col.TEXT, 1f * d)
    private val cursorBox = Paints.fill(0xE0161920.toInt())
    private val cursorText = Paints.text(Col.TEXT, (if (compact) 12f else 15f) * d, bold = true)
    private val title = Paints.text(Col.DIM, (if (compact) 11f else 13f) * d)
    private val path = Path()
    private val r = RectF()

    private val yLo = -60f
    private val yHi = 0f
    /** 화면에 보이는 시간 길이(초). null이면 자동 (전체, 최대 10분) */
    private var windowSec: Double? = null
    private var cursorX: Float? = null

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(det: ScaleGestureDetector): Boolean {
            val cur = windowSec ?: autoWindow()
            windowSec = (cur / det.scaleFactor).coerceIn(5.0, max(5.0, totalSeconds()))
            return true
        }
    })
    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onDoubleTap(e: MotionEvent): Boolean { windowSec = null; return true }
        override fun onLongPress(e: MotionEvent) {
            cursorX = e.x
            parent?.requestDisallowInterceptTouchEvent(true)
        }
    })

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.pointerCount >= 2) parent?.requestDisallowInterceptTouchEvent(true)
        scaleDetector.onTouchEvent(e)
        gestures.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (cursorX != null) cursorX = e.x
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                cursorX = null
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    private fun totalSeconds() = MeterModel.history.size * MeterModel.HOP_SECONDS
    private fun autoWindow() = totalSeconds().coerceIn(30.0, 600.0)

    override fun onDraw(c: Canvas) {
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bg)
        val st = MeterModel.state
        val pad = 8f * d
        val left = pad + 34f * d
        val right = width - pad
        val top = pad + title.textSize + 6f * d
        val bottom = height - pad - timeText.textSize - 6f * d
        r.set(left, top, right, bottom); c.drawRect(r, plotBg)
        c.drawText("Loudness History", left, pad + title.textSize, title)

        fun yOf(v: Float) = bottom - ((v - yLo) / (yHi - yLo)).coerceIn(0f, 1f) * (bottom - top)

        var v = yHi
        while (v >= yLo) {
            val y = yOf(v)
            c.drawLine(left, y, right, y, grid)
            c.drawText(String.format(Locale.US, "%.0f", v), left - 4f * d, y + tickText.textSize * 0.35f, tickText)
            v -= if (compact) 12f else 6f
        }
        val ty = yOf(st.loudnessTarget)
        c.drawLine(left, ty, right, ty, target)

        val win = windowSec ?: autoWindow()
        val hop = MeterModel.HOP_SECONDS
        val plotW = right - left

        MeterModel.history.read { m, s, i, size ->
            val endIdx = size                         // 오른쪽 끝 = 최신
            val startIdx = endIdx - (win / hop)       // (음수면 왼쪽이 비어 있음)
            val idxPerPx = (win / hop) / plotW
            fun xOf(idx: Int) = left + ((idx - startIdx) / (win / hop) * plotW).toFloat()

            // 시간 눈금
            val tStep = niceStep(win / 5.0)
            val tEnd = endIdx * hop
            var t = kotlin.math.ceil(max(0.0, tEnd - win) / tStep) * tStep
            while (t <= tEnd + 1e-6) {
                val x = xOf((t / hop).toInt())
                c.drawLine(x, top, x, bottom, grid)
                c.drawText(Fmt.time(t), x, height - pad, timeText)
                t += tStep
            }

            fun trace(arr: FloatArray, paint: Paint, peakDecimate: Boolean) {
                path.reset()
                var pen = false
                var px = 0
                while (px <= plotW.toInt()) {
                    val a = (startIdx + px * idxPerPx).toInt()
                    val b = (startIdx + (px + 1) * idxPerPx).toInt().coerceAtLeast(a + 1)
                    var value = Float.NaN
                    for (k in max(0, a) until min(size, b)) {
                        val x = arr[k]
                        if (x.isValid() && (value.isNaN() || (peakDecimate && x > value))) value = x
                        if (!peakDecimate && value.isValid()) break
                    }
                    if (value.isValid()) {
                        val y = yOf(value)
                        if (pen) path.lineTo(left + px, y) else path.moveTo(left + px, y)
                        pen = true
                    } else pen = false
                    px++
                }
                c.drawPath(path, paint)
            }

            c.save()
            c.clipRect(left, top, right, bottom)
            if (Prefs.showM) trace(m, mPaint, true)
            if (Prefs.showS) trace(s, sPaint, false)
            if (Prefs.showI) {
                // Integrated: 타깃(+허용오차) 초과 구간은 빨간색
                var prevX = Float.NaN; var prevY = 0f; var prevV = Float.NaN
                var px = 0
                val limit = st.loudnessTarget + st.tolerance
                while (px <= plotW.toInt()) {
                    val k = (startIdx + px * idxPerPx).toInt()
                    if (k in 0 until size && i[k].isValid()) {
                        val x = left + px; val y = yOf(i[k])
                        if (!prevX.isNaN()) c.drawLine(prevX, prevY, x, y, if (i[k] > limit || prevV > limit) iOver else iPaint)
                        prevX = x; prevY = y; prevV = i[k]
                    } else prevX = Float.NaN
                    px++
                }
            }
            c.restore()

            // 커서 수치
            val cx = cursorX
            if (cx != null && cx in left..right) {
                c.drawLine(cx, top, cx, bottom, cursorLine)
                val k = (startIdx + (cx - left) * idxPerPx).toInt().coerceIn(0, max(0, size - 1))
                if (size > 0) {
                    val txt = "${Fmt.time((k + 1) * hop)}  M ${Fmt.lufs(m[k])}  S ${Fmt.lufs(s[k])}  I ${Fmt.lufs(i[k])}"
                    val w = cursorText.measureText(txt) + 16f * d
                    val bx = (cx - w / 2).coerceIn(left, right - w)
                    r.set(bx, top + 4f * d, bx + w, top + 8f * d + cursorText.textSize * 1.4f)
                    c.drawRoundRect(r, 6f * d, 6f * d, cursorBox)
                    c.drawText(txt, bx + 8f * d, top + 6f * d + cursorText.textSize * 1.1f, cursorText)
                }
            }
        }
    }

    private fun niceStep(raw: Double): Double {
        val steps = doubleArrayOf(1.0, 2.0, 5.0, 10.0, 15.0, 30.0, 60.0, 120.0, 300.0, 600.0, 900.0, 1800.0, 3600.0)
        return steps.firstOrNull { it >= raw } ?: 3600.0
    }
}
