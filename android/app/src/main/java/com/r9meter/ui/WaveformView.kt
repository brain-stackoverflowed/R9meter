package com.r9meter.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.r9meter.model.MeterModel
import kotlin.math.max
import kotlin.math.min

/**
 * Waveform (MiniMeters 스타일): 실시간 스크롤 파형.
 *  - 열 하나 = PC에서 256 샘플(48 kHz에서 5.3 ms)의 최소·최대 + 저/중/고역 레벨
 *  - Color: Static(테마 선 색) / Multi-Band(저역 빨강·중역 초록·고역 파랑) / Color Map(주파수 무게중심 → 테마 컬러맵)
 *  - 채널: L/R · M/S (두 줄) 또는 하나 · Speed: 열 몇 개를 한 픽셀 열로 합칠지
 *  - Loop: 끄면 스크롤, 켜면 고정 화면에 왼쪽부터 덮어쓰기
 *  새 열만 비트맵에 써서 저사양에서도 가벼움.
 */
class WaveformView(ctx: Context, private val onOptions: () -> Unit) : MeterView(ctx) {
    override val title = "Waveform"
    private val cols = 600
    private val laneH = 160
    private var lanes = 2
    private var bmp: Bitmap = Bitmap.createBitmap(cols, laneH * 2, Bitmap.Config.ARGB_8888)
    private var colPx = IntArray(laneH * 2)
    private var writeX = 0
    private var lastTotal = -1L
    private var optKey = -1
    // 합치기용
    private val aggMin = IntArray(4); private val aggMax = IntArray(4); private val aggBand = IntArray(3)
    private var aggN = 0

    private val bmpPaint = Paint()
    private val plotBg = Paints.fill(Col.PLOT)
    private val center = Paints.stroke(Col.GRID, 1f * d)
    private val cursor = Paints.stroke(Col.TEXT, 1f * d)
    private val laneText = Paints.text(Col.DIM, 11f * d, Paints.bold)
    private val src = Rect()
    private val dst = RectF()

    override fun showOptions() = onOptions()
    override fun needsRedraw() = MeterModel.scope.colTotal != lastTotal || layoutOrPrefsChanged()

    private fun laneChannels(): IntArray = when (Prefs.wfChannels) {
        1 -> intArrayOf(2, 3); 2 -> intArrayOf(0); 3 -> intArrayOf(1); 4 -> intArrayOf(2); 5 -> intArrayOf(3); else -> intArrayOf(0, 1)
    }

    private fun ensureBitmap(n: Int) {
        val key = n * 1000 + Prefs.wfColor * 10 + Prefs.wfSpeed + (if (Prefs.wfLoop) 100 else 0)
        if (key == optKey) return
        optKey = key
        if (n != lanes || bmp.height != laneH * n) {
            lanes = n
            bmp = Bitmap.createBitmap(cols, laneH * n, Bitmap.Config.ARGB_8888)
            colPx = IntArray(laneH * n)
        } else bmp.eraseColor(0)
        writeX = 0
    }

    private fun columnColor(lo: Int, mid: Int, hi: Int): Int = when (Prefs.wfColor) {
        1 -> BandColor.fromBytes(lo, mid, hi)
        2 -> Themes.mapColor(0.25f + 0.75f * BandColor.centroid(lo, mid, hi))
        else -> Col.LINE
    }

    private fun ingest(chs: IntArray) {
        val speed = when (Prefs.wfSpeed) { 0 -> 1; 2 -> 4; 3 -> 8; else -> 2 }
        val sc = MeterModel.scope
        if (lastTotal < 0) lastTotal = max(0L, sc.colTotal - cols.toLong() * speed)
        lastTotal = sc.forEachColumn(lastTotal) { ring, o ->
            for (c in 0 until 4) {
                val mn = ring[o + c * 2].toInt(); val mx = ring[o + c * 2 + 1].toInt()
                if (aggN == 0) { aggMin[c] = mn; aggMax[c] = mx } else { aggMin[c] = min(aggMin[c], mn); aggMax[c] = max(aggMax[c], mx) }
            }
            for (b in 0 until 3) { val v = ring[o + 8 + b].toInt() and 0xFF; aggBand[b] = if (aggN == 0) v else max(aggBand[b], v) }
            if (++aggN >= speed) {
                val color = columnColor(aggBand[0], aggBand[1], aggBand[2])
                java.util.Arrays.fill(colPx, 0)
                for (l in chs.indices) {
                    val ch = chs[l]
                    val base = l * laneH
                    val half = laneH / 2f
                    // 위쪽이 +, 화면 행 = 가운데 − 값
                    val y0 = (half - aggMax[ch] / 127f * (half - 1)).toInt().coerceIn(0, laneH - 1)
                    val y1 = (half - aggMin[ch] / 127f * (half - 1)).toInt().coerceIn(0, laneH - 1)
                    for (y in min(y0, y1)..max(y0, y1)) colPx[(base + y)] = color
                }
                bmp.setPixels(colPx, 0, 1, writeX, 0, 1, laneH * lanes)
                writeX = (writeX + 1) % cols
                aggN = 0
            }
        }
    }

    override fun onDraw(c: Canvas) {
        val chs = laneChannels()
        ensureBitmap(chs.size)
        ingest(chs)
        c.drawColor(Col.PANEL)
        val pad = 6f * d
        val left = pad; val right = width - pad; val top = pad; val bottom = height - pad
        dst.set(left, top, right, bottom); c.drawRect(dst, plotBg)
        // 세로로 긴 패널(전체화면 등): 시간이 위→아래로 흐르고 채널이 좌우 두 줄
        val vertical = height > width * 1.2f
        if (vertical) {
            c.save()
            c.translate(left, bottom); c.rotate(-90f)   // 로컬 x(시간, 최신 = 끝) → 화면 위, 로컬 y(채널) → 화면 오른쪽
            drawStrip(c, bottom - top, right - left)
            c.restore()
            val lw = (right - left) / lanes
            for (l in chs.indices) c.drawText(NAMES[chs[l]], left + lw * l + 6f * d, top + laneText.textSize + 4f * d, laneText)
        } else {
            c.save(); c.translate(left, top)
            drawStrip(c, right - left, bottom - top)
            c.restore()
            val lh = (bottom - top) / lanes
            for (l in chs.indices) c.drawText(NAMES[chs[l]], left + 6f * d, top + lh * l + laneText.textSize + 4f * d, laneText)
        }
    }

    /** 로컬 좌표 (0,0)-(w,h)에 가로 방향(시간 →)으로 그림 */
    private fun drawStrip(c: Canvas, w: Float, h: Float) {
        val lh = h / lanes
        for (l in 0 until lanes) { val cy = lh * l + lh / 2; c.drawLine(0f, cy, w, cy, center) }
        if (Prefs.wfLoop) {
            src.set(0, 0, cols, laneH * lanes); dst.set(0f, 0f, w, h)
            c.drawBitmap(bmp, src, dst, bmpPaint)
            val x = writeX.toFloat() / cols * w
            c.drawLine(x, 0f, x, h, cursor)
        } else {
            // 오래된 부분(writeX..끝) → 왼쪽, 최신(0..writeX) → 오른쪽
            val olderW = (cols - writeX).toFloat() / cols * w
            if (writeX < cols) { src.set(writeX, 0, cols, laneH * lanes); dst.set(0f, 0f, olderW, h); c.drawBitmap(bmp, src, dst, bmpPaint) }
            if (writeX > 0) { src.set(0, 0, writeX, laneH * lanes); dst.set(olderW, 0f, w, h); c.drawBitmap(bmp, src, dst, bmpPaint) }
        }
    }

    companion object { private val NAMES = arrayOf("L", "R", "M", "S") }
}
