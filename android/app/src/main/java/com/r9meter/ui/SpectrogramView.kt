package com.r9meter.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import com.r9meter.model.MeterModel
import kotlin.math.ln
import kotlin.math.max

/**
 * Spectrogram (Insight 2 스타일).
 *  2D: 세로 = 주파수(로그), 가로 = 시간, 밝기/색 = 레벨. 새 열만 비트맵에 써서 스크롤 → 저사양에서도 가벼움
 *  3D: 경량 워터폴 (최근 열들을 겹쳐 그림). 카메라: Front / Diagonal / Side
 */
class SpectrogramView(ctx: Context, private val onOptions: () -> Unit) : MeterView(ctx) {
    override val title = "Spectrogram"
    private val cols = 480
    private var rows = 256
    private var bmp: Bitmap = Bitmap.createBitmap(cols, rows, Bitmap.Config.ARGB_8888)
    private var colPixels = IntArray(rows)
    private var writeX = 0
    private var lastTotal = 0L
    private var lut = IntArray(256)
    private var lutKey = -1
    private val agg = IntArray(1024)
    private var aggCount = 0

    // 3D용: 최근 열 (축소)
    private val wfLines = 56
    private val wfPoints = 96
    private val wf = Array(wfLines) { FloatArray(wfPoints) }
    private var wfHead = 0
    private var wfFilled = 0

    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val plotBg = Paints.fill(0xFF0C0E12.toInt())
    private val tickText = Paints.text(Col.TICK, 11f * d)
    private val grid = Paints.stroke(0x332C313A, 1f * d)
    private val wfFill = Paints.fill(Col.PANEL)
    private val wfStroke = Paints.stroke(Col.TEXT, 1.3f * d)
    private val path = Path()
    private val src = Rect()
    private val dst = RectF()
    private var colTimes = LongArray(32)
    private var colTimeIdx = 0

    override fun showOptions() = onOptions()
    override fun needsRedraw() = MeterModel.spectrogram.total != lastTotal || layoutOrPrefsChanged()

    private fun rebuildLut() {
        val key = Prefs.sgColor * 10 + Prefs.sgFloor
        if (key == lutKey) return
        lutKey = key
        val floorDb = when (Prefs.sgFloor) { 0 -> -80f; 2 -> -120f; else -> -100f }
        for (b in 0 until 256) {
            val db = b * 120f / 255f - 120f
            val t = ((db - floorDb) / -floorDb).coerceIn(0f, 1f)
            lut[b] = palette(t, Prefs.sgColor)
        }
    }

    /** 0..1 → 색. Hot: 검정→보라→빨강→주황→노랑→흰색 */
    private fun palette(t: Float, scheme: Int): Int {
        val stops: Array<IntArray> = when (scheme) {
            1 -> arrayOf(intArrayOf(8, 10, 14), intArrayOf(20, 40, 90), intArrayOf(30, 110, 190), intArrayOf(80, 200, 230), intArrayOf(230, 250, 255))
            2 -> arrayOf(intArrayOf(8, 10, 14), intArrayOf(70, 72, 78), intArrayOf(150, 152, 158), intArrayOf(210, 212, 216), intArrayOf(255, 255, 255))
            else -> arrayOf(intArrayOf(8, 8, 14), intArrayOf(90, 20, 110), intArrayOf(200, 40, 70), intArrayOf(245, 120, 40), intArrayOf(255, 210, 90), intArrayOf(255, 255, 230))
        }
        val pos = t * (stops.size - 1)
        val i = pos.toInt().coerceIn(0, stops.size - 2)
        val f = pos - i
        val a = stops[i]; val b = stops[i + 1]
        return Color.rgb((a[0] + (b[0] - a[0]) * f).toInt(), (a[1] + (b[1] - a[1]) * f).toInt(), (a[2] + (b[2] - a[2]) * f).toInt())
    }

    private fun ingest() {
        val speed = when (Prefs.sgSpeed) { 0 -> 1; 2 -> 4; else -> 2 }
        lastTotal = MeterModel.spectrogram.forEachSince(lastTotal) { col ->
            colTimes[colTimeIdx++ % colTimes.size] = System.nanoTime()
            if (col.size != rows) {
                rows = col.size
                bmp = Bitmap.createBitmap(cols, rows, Bitmap.Config.ARGB_8888)
                colPixels = IntArray(rows)
                writeX = 0
            }
            // 속도 설정: 여러 열을 최대값으로 합쳐서 한 열로
            for (k in 0 until rows) {
                val v = col[k].toInt() and 0xFF
                agg[k] = if (aggCount == 0) v else max(agg[k], v)
            }
            if (++aggCount >= speed) {
                for (k in 0 until rows) colPixels[rows - 1 - k] = lut[agg[k]]
                bmp.setPixels(colPixels, 0, 1, writeX, 0, 1, rows)
                writeX = (writeX + 1) % cols
                // 3D 워터폴용 축소 열
                val line = wf[wfHead]
                for (p in 0 until wfPoints) {
                    val a = p * rows / wfPoints; val b = max(a + 1, (p + 1) * rows / wfPoints)
                    var m = 0
                    for (k in a until b) m = max(m, agg[k])
                    line[p] = m / 255f
                }
                wfHead = (wfHead + 1) % wfLines
                wfFilled = minOf(wfFilled + 1, wfLines)
                aggCount = 0
            }
        }
    }

    override fun onDraw(c: Canvas) {
        rebuildLut()
        ingest()
        c.drawColor(Col.PANEL)
        val pad = 8f * d
        val left = pad
        val right = width - pad - 34f * d
        val top = pad
        val bottom = height - pad
        dst.set(left, top, right, bottom)
        c.drawRect(dst, plotBg)

        if (Prefs.sgMode == 1) { draw3D(c, left, top, right, bottom); return }

        // 2D: 오래된 부분(writeX..끝) → 왼쪽, 최신(0..writeX) → 오른쪽
        val w = right - left
        val olderW = (cols - writeX).toFloat() / cols * w
        src.set(writeX, 0, cols, rows); dst.set(left, top, left + olderW, bottom)
        if (writeX < cols) c.drawBitmap(bmp, src, dst, bmpPaint)
        if (writeX > 0) { src.set(0, 0, writeX, rows); dst.set(left + olderW, top, right, bottom); c.drawBitmap(bmp, src, dst, bmpPaint) }

        val fMin = MeterModel.spectrogram.fMin
        val fMax = MeterModel.spectrogram.fMax
        val lnMin = ln(fMin); val lnSpan = ln(fMax) - lnMin
        for (f in FREQS) {
            if (f > fMax) break
            val y = bottom - (ln(f) - lnMin) / lnSpan * (bottom - top)
            c.drawLine(left, y, right, y, grid)
            c.drawText(Fmt.freq(f), right + 6f * d, y + tickText.textSize * 0.35f, tickText)
        }
    }

    private fun draw3D(c: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        val w = right - left
        val h = bottom - top
        // 카메라별 깊이 방향 오프셋
        val (dx, dy) = when (Prefs.sgCamera) { 0 -> 0f to -0.45f; 2 -> 0.45f to -0.12f; else -> 0.28f to -0.38f }
        val baseW = w * (1f - kotlin.math.abs(dx))
        val ampH = h * 0.45f
        val n = wfFilled
        for (j in 0 until n) { // 오래된 것(뒤)부터
            val idx = (wfHead - n + j + wfLines) % wfLines
            val depth = 1f - j.toFloat() / maxOf(1, wfLines - 1) // 1 = 가장 뒤
            val ox = left + (if (dx >= 0) dx * w * depth else 0f)
            val oy = bottom + dy * h * depth
            val line = wf[idx]
            path.reset()
            path.moveTo(ox, oy)
            var peak = 0f
            for (p in 0 until wfPoints) {
                val x = ox + p.toFloat() / (wfPoints - 1) * baseW
                val v = line[p]
                peak = max(peak, v)
                path.lineTo(x, oy - v * v * ampH)
            }
            path.lineTo(ox + baseW, oy)
            path.close()
            c.drawPath(path, wfFill)
            wfStroke.color = lut[(peak * 255).toInt().coerceIn(0, 255)]
            wfStroke.alpha = (90 + 165 * (1f - depth)).toInt()
            c.drawPath(path, wfStroke)
        }
    }

    companion object {
        private val FREQS = floatArrayOf(100f, 200f, 500f, 1000f, 2000f, 5000f, 10000f, 20000f)
    }
}
