package com.r9meter.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.r9meter.model.MeterModel
import kotlin.math.max

/** Spectrogram 색표 (Insight: Grayscale / Hot / Ice). 입력 바이트 0..255 = −120..0 dB */
object SgPalette {
    val names = listOf("Grayscale", "Hot", "Ice", "테마 컬러맵")
    /** floorDb(검정) ~ topDb(가장 밝음) 사이를 색으로 */
    fun fill(lut: IntArray, scheme: Int, floorDb: Float, topDb: Float = 0f) {
        val span = (topDb - floorDb).coerceAtLeast(10f)
        for (b in 0 until 256) {
            val db = b * 120f / 255f - 120f
            lut[b] = color(((db - floorDb) / span).coerceIn(0f, 1f), scheme)
        }
    }

    private val GRAY = arrayOf(intArrayOf(10, 11, 13), intArrayOf(60, 62, 66), intArrayOf(135, 137, 141), intArrayOf(205, 207, 210), intArrayOf(255, 255, 255))
    private val HOT = arrayOf(intArrayOf(8, 8, 12), intArrayOf(90, 20, 110), intArrayOf(200, 40, 70), intArrayOf(245, 120, 40), intArrayOf(255, 210, 90), intArrayOf(255, 255, 230))
    private val ICE = arrayOf(intArrayOf(8, 10, 14), intArrayOf(20, 40, 90), intArrayOf(30, 110, 190), intArrayOf(80, 200, 230), intArrayOf(230, 250, 255))

    fun color(t: Float, scheme: Int): Int {
        if (scheme == 3) return Themes.mapColor(t)
        val stops = when (scheme) { 1 -> HOT; 2 -> ICE; else -> GRAY }
        val pos = t * (stops.size - 1)
        val i = pos.toInt().coerceIn(0, stops.size - 2)
        val f = pos - i
        val a = stops[i]; val b = stops[i + 1]
        return Color.rgb((a[0] + (b[0] - a[0]) * f).toInt(), (a[1] + (b[1] - a[1]) * f).toInt(), (a[2] + (b[2] - a[2]) * f).toInt())
    }
}

/**
 * Spectrogram 열을 "한 줄 = 한 시점" 비트맵에 쌓는 링 버퍼. 화면 픽셀에 1:1로 맞춤:
 *  - 가로: 비트맵 폭 = 그리는 영역의 실제 픽셀 수. 픽셀 하나에 빈 여러 개가 겹치면 가장 큰 값(피크 보존)
 *  - 세로: 한 줄 = 정확히 rowPx 픽셀 (늘리거나 줄이지 않음 → 줄 높이가 고르고 선명)
 *  새 줄만 setPixels → 저사양에서도 가벼움. 원본 바이트도 보관 (말풍선 dB 표시용).
 *  영역 크기가 바뀌면(configure) 기록을 지우고 다시 쌓음.
 */
class ScrollImage {
    /** 화면 가로 픽셀 수 = 비트맵 폭 */
    var bins = 0
        private set
    var rows = 0
        private set
    /** 한 줄 높이 (실제 픽셀) */
    val rowPx = 2
    private var bmp: Bitmap? = null
    private var line = IntArray(0)
    private var raw = ByteArray(0)
    /** 다음에 쓸 줄 (위로 올라가며 씀 → head가 가장 최신) */
    private var head = 0
    var filled = 0
        private set
    private var agg = IntArray(0)
    private var aggCount = 0
    private var lastTotal = -1L
    private var srcBins = 0
    private var mapA = IntArray(0)   // 픽셀 k가 덮는 원본 빈 범위 [mapA, mapB)
    private var mapB = IntArray(0)
    val lut = IntArray(256)
    private var lutKey = -1
    private val src = Rect()
    private val dst = RectF()
    private val paint = Paint()   // 보간 없음 (1:1이라 필요 없음, 경계 선명)

    /** 한 줄이 나타내는 시간 (초) — 실제 도착 간격으로 추정 */
    var rowSeconds = 0.021f
        private set
    private var lastNanos = 0L

    /** 그리는 영역의 실제 픽셀 크기 (폭, 높이). 바뀌면 다시 만듦 */
    fun configure(widthPx: Int, heightPx: Int) {
        val w = widthPx.coerceIn(16, 2048)
        val r = (heightPx / rowPx + 6).coerceIn(8, 1200)
        if (w == bins && r == rows) return
        bins = w; rows = r
        bmp = Bitmap.createBitmap(w, r, Bitmap.Config.ARGB_8888).apply { eraseColor(lut[0]) }
        line = IntArray(w); raw = ByteArray(w * r); agg = IntArray(w)
        head = 0; filled = 0; aggCount = 0; srcBins = 0
        rebuildTilt(tiltDb)
    }

    /** 화면에 보이는 줄 수 */
    fun visibleRows(heightPx: Float) = minOf(rows, kotlin.math.ceil(heightPx / rowPx).toInt())

    fun setPalette(scheme: Int, floorDb: Float, topDb: Float = 0f) {
        val key = scheme * 1000000 + floorDb.toInt() * 1000 + topDb.toInt()
        if (key != lutKey) { lutKey = key; SgPalette.fill(lut, scheme, floorDb, topDb); repaintAll() }
    }

    // 색에만 적용하는 기울기 (고역이 어둡게 묻히지 않게). 원본 값(말풍선 dB)은 그대로
    private var tiltB = IntArray(0)
    private var tiltKey = Float.NaN
    private var tiltF0 = 20f; private var tiltF1 = 20000f
    fun setTilt(dbPerOct: Float, fMin: Float, fMax: Float) {
        val key = dbPerOct * 7919f + fMin + fMax * 3f + bins * 13f
        if (key == tiltKey) return
        tiltKey = key; tiltF0 = fMin; tiltF1 = fMax
        rebuildTilt(dbPerOct)
        repaintAll()
    }
    private var tiltDb = 0f
    private fun rebuildTilt(dbPerOct: Float) {
        tiltDb = dbPerOct
        if (tiltB.size != bins) tiltB = IntArray(bins)
        val oct = kotlin.math.ln(tiltF1 / tiltF0) / kotlin.math.ln(2f)
        for (k in 0 until bins) {
            val octFrom1k = kotlin.math.ln(tiltF0 / 1000f) / kotlin.math.ln(2f) + oct * (k + 0.5f) / bins
            tiltB[k] = Math.round(dbPerOct * octFrom1k * 255f / 120f)
        }
    }
    private fun colorOf(k: Int, v: Int) = lut[(v + (if (k < tiltB.size) tiltB[k] else 0)).coerceIn(0, 255)]
    /** 기울기를 적용한 값 (0..255) — 3D 높이용 */
    fun tiltedAt(age: Int, bin: Int): Int {
        val v = valueAt(age, bin)
        return if (v < 0) v else (v + (if (bin < tiltB.size) tiltB[bin] else 0)).coerceIn(0, 255)
    }

    private fun repaintAll() {
        val b = bmp ?: return
        for (r in 0 until rows) {
            for (k in 0 until bins) line[k] = colorOf(k, raw[r * bins + k].toInt() and 0xFF)
            b.setPixels(line, 0, bins, 0, r, bins, 1)
        }
    }

    /** 지금까지 만든 줄 수 (부드러운 스크롤 계산용) */
    var rowsTotal = 0L
        private set

    // 부드러운 스크롤: 화면 위치를 일정한 속도로 실제 줄 수에 따라가게 (데이터가 묶여 와도 일정하게 흐름)
    private var displayPos = 0.0
    /** 이번 프레임에 위로 밀어 그릴 줄 수 (0..4). 0보다 크면 다음 프레임도 다시 그려야 함 */
    fun smoothOffset(dt: Float): Float {
        val target = rowsTotal.toDouble()
        displayPos += dt / maxOf(0.005f, rowSeconds)
        if (target - displayPos > 4.0 || displayPos > target) displayPos = minOf(target, maxOf(displayPos, target - 1.0))
        return (target - displayPos).toFloat()
    }

    /** 원본 빈 수가 바뀌면 픽셀 ↔ 빈 매핑을 다시 계산 */
    private fun rebuildMap(n: Int) {
        srcBins = n
        if (mapA.size != bins) { mapA = IntArray(bins); mapB = IntArray(bins) }
        for (k in 0 until bins) {
            val a = (k.toLong() * n / bins).toInt()
            val b = ((k + 1).toLong() * n / bins).toInt()
            mapA[k] = a.coerceIn(0, n - 1); mapB[k] = b.coerceIn(mapA[k] + 1, n)
        }
    }

    /** 새 열을 가져와 쌓음. speed = 몇 열을 한 줄로 합칠지. @return 새 줄이 생겼는지 */
    fun ingest(speed: Int, onRow: ((IntArray, Int) -> Unit)? = null): Boolean {
        val sg = MeterModel.spectrogram
        if (bins == 0) { lastTotal = sg.total; return false }
        if (lastTotal < 0) lastTotal = maxOf(0L, sg.total - rows.toLong() * speed)
        var added = false
        lastTotal = sg.forEachSince(lastTotal) { col ->
            val n = col.size
            if (n == 0) return@forEachSince
            if (n != srcBins) rebuildMap(n)
            for (k in 0 until bins) {
                var m = 0
                var b = mapA[k]; val e = mapB[k]
                while (b < e) { val v = col[b].toInt() and 0xFF; if (v > m) m = v; b++ }
                agg[k] = if (aggCount == 0) m else max(agg[k], m)
            }
            if (++aggCount >= speed) {
                head = (head - 1 + rows) % rows
                val base = head * bins
                for (k in 0 until bins) { line[k] = colorOf(k, agg[k]); raw[base + k] = agg[k].toByte() }
                bmp?.setPixels(line, 0, bins, 0, head, bins, 1)
                filled = minOf(filled + 1, rows)
                rowsTotal++
                onRow?.invoke(agg, bins)
                aggCount = 0
                added = true
                val now = System.nanoTime()
                if (lastNanos != 0L) {
                    val dt = ((now - lastNanos) / 1e9f).coerceIn(0.005f, 1f)
                    rowSeconds += (dt - rowSeconds) * 0.05f
                }
                lastNanos = now
            }
        }
        return added
    }

    /** age 0 = 최신 줄. 값 0..255, 없으면 -1 */
    fun valueAt(age: Int, bin: Int): Int {
        if (age < 0 || age >= filled || bin < 0 || bin >= bins) return -1
        return raw[((head + age) % rows) * bins + bin].toInt() and 0xFF
    }

    /**
     * (left, top)부터 1:1로 그림: 가로 = bins 픽셀(영역 폭과 같음), 세로 = 줄마다 rowPx 픽셀.
     * 최신이 위. 영역을 넘는 부분은 호출하는 쪽이 clip.
     */
    fun draw(c: Canvas, left: Float, top: Float, visibleRows: Int) {
        val b = bmp ?: return
        val vis = visibleRows.coerceIn(1, rows)
        val firstLen = minOf(vis, rows - head)            // head..끝
        val y1 = top + firstLen * rowPx
        src.set(0, head, bins, head + firstLen); dst.set(left, top, left + bins, y1)
        c.drawBitmap(b, src, dst, paint)
        val rest = vis - firstLen
        if (rest > 0) { src.set(0, 0, bins, rest); dst.set(left, y1, left + bins, y1 + rest * rowPx); c.drawBitmap(b, src, dst, paint) }
    }
}
