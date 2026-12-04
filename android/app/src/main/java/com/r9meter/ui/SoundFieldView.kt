package com.r9meter.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.view.MotionEvent
import com.r9meter.model.MeterModel
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Sound Field (Insight 2 스타일): Polar Sample / Polar Level / Lissajous, 상관도(오른쪽), 밸런스(아래).
 * 점은 작은 비트맵에 찍고 매 프레임 조금씩 흐리게 → 잔상 효과를 싸게 구현.
 */
class SoundFieldView(ctx: Context, private val onOptions: () -> Unit) : MeterView(ctx) {
    override val title = "Sound Field"
    private val bmpW = 360
    private var bmpH = 180
    private var bmp: Bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
    private var bc = Canvas(bmp)
    private var bmpMode = -1
    private val pts = FloatArray(8192)
    private val fadePaint = Paints.fill(0x00000000).apply { xfermode = android.graphics.PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
    private val dotPaint = Paints.stroke(Col.LINE, 1.6f).apply { isAntiAlias = false; strokeCap = Paint.Cap.SQUARE }
    private val clipPaint = Paints.stroke(Col.RED, 1.8f).apply { isAntiAlias = false; strokeCap = Paint.Cap.SQUARE }
    private val dotBuf = FloatArray(8192)
    private val clipBuf = FloatArray(1024)
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val frame = Paints.stroke(0xFF4A505A.toInt(), 1.2f * d)
    private val safe = Paints.stroke(0xFF3A3F48.toInt(), 1f * d)
    private val levelFill = Paints.fill(0x70A9ACB0)
    private val levelLine = Paints.stroke(0xFFF0F0F0.toInt(), 1.6f * d)
    private val levelPath = android.graphics.Path()
    private val env = FloatArray(64)
    private val plot = RectF()
    private val label = Paints.text(Col.TICK, 11f * d)
    private val labelC = Paints.text(Col.TICK, 11f * d, align = Paint.Align.CENTER)
    private val labelR = Paints.text(Col.TICK, 11f * d, align = Paint.Align.RIGHT)
    private val marker = Paints.fill(Col.GREEN)
    private val pillStroke = Paints.stroke(0xFF4A505A.toInt(), 1f * d)
    private val pillSel = Paints.stroke(Col.GREEN, 1.4f * d)
    private val pillText = Paints.text(Col.TEXT, 13f * d, align = Paint.Align.CENTER)
    private val pillTextSel = Paints.text(Col.GREEN, 13f * d, align = Paint.Align.CENTER)
    private val r = RectF()
    private val pills = Array(3) { RectF() }
    private val corrS = Smoother(0.1f)
    private val balS = Smoother(0.1f)
    private var lastSeq = -1L
    private var fading = 0

    private val bandBuf = FloatArray(4096)
    private val bandPaints = arrayOf(0xFFFF5A4E.toInt(), 0xFF7CE38B.toInt(), 0xFF5AA9FF.toInt()).map {
        Paints.stroke(it, 1.6f).apply { isAntiAlias = false; strokeCap = Paint.Cap.SQUARE }
    }
    private val corrS3 = Array(3) { Smoother(0.1f) }
    private val bandMarkColors = intArrayOf(0xFFFF5A4E.toInt(), 0xFF7CE38B.toInt(), 0xFF5AA9FF.toInt())
    private val diamond = android.graphics.Path()

    /** L/R 점들을 비트맵에 찍음 (Polar Sample: 반원, Lissajous: 사각형) */
    private fun plotPoints(src: FloatArray, n: Int, mode: Int, paint: Paint) {
        var nd = 0; var nc = 0
        for (k in 0 until n) {
            val l = src[2 * k]; val rr = src[2 * k + 1]
            var x = (rr - l) * 0.70710678f
            var y = (l + rr) * 0.70710678f
            val mag = sqrt(x * x + y * y)
            if (mag < 1e-5f) continue
            val s = sqrt(min(mag, 1f)) / mag // 작은 신호도 보이게 (각도는 유지)
            x *= s; y *= s
            val clipped = kotlin.math.abs(l) > 1f || kotlin.math.abs(rr) > 1f
            val px: Float; val py: Float
            if (mode == 0) { // Polar Sample: 아래 반은 위로 접음
                if (y < 0) { x = -x; y = -y }
                px = (x * 0.5f + 0.5f) * bmpW; py = bmpH - y * bmpH
            } else { // Lissajous
                px = (x * 0.5f + 0.5f) * bmpW; py = (0.5f - y * 0.5f) * bmpH
            }
            if (clipped) { if (nc + 2 <= clipBuf.size) { clipBuf[nc++] = px; clipBuf[nc++] = py } }
            else if (nd + 2 <= dotBuf.size) { dotBuf[nd++] = px; dotBuf[nd++] = py }
        }
        // 점 수백 개를 한 번의 호출로 (개별 drawRect보다 훨씬 가벼움)
        if (nd > 0) bc.drawPoints(dotBuf, 0, nd, paint)
        if (nc > 0) bc.drawPoints(clipBuf, 0, nc, clipPaint)
    }

    override fun showOptions() = onOptions()
    override fun needsRedraw() = MeterModel.soundField.seq != lastSeq || fading > 0 || layoutOrPrefsChanged()

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_DOWN) return true
        if (e.action == MotionEvent.ACTION_UP) {
            pills.forEachIndexed { i, p -> if (p.contains(e.x, e.y)) { Prefs.sfMode = i; return true } }
            clearBitmap() // 탭하면 잔상 지우기 (Insight와 동일)
        }
        return true
    }

    private fun clearBitmap() = bmp.eraseColor(0)

    private fun ensureBitmap() {
        val mode = Prefs.sfMode
        if (mode == bmpMode) return
        bmpMode = mode
        bmpH = if (mode == 2) bmpW else bmpW / 2
        bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        bc = Canvas(bmp)
    }

    override fun onDraw(c: Canvas) {
        lastSeq = MeterModel.soundField.seq
        ensureBitmap()
        val sf = MeterModel.soundField
        val n = sf.take(pts)
        val dt = frameDt
        val mode = Prefs.sfMode

        // 잔상: 기존 점을 약 1.5초에 걸쳐 흐리게
        fadePaint.color = 0
        fadePaint.alpha = (255 * (1f - kotlin.math.exp(-dt / 0.45f))).toInt().coerceIn(1, 255)
        bc.drawRect(0f, 0f, bmpW.toFloat(), bmpH.toFloat(), fadePaint)
        fading = if (n > 0) 90 else max(0, fading - 1)

        if (mode != 1) {
            val sc = MeterModel.scope
            when (Prefs.sfColor) {
                2 -> { // Multi-Band: 저/중/고역 점을 각각 빨강/초록/파랑으로 겹쳐 그림
                    for (b in 0 until 3) {
                        val nb = sc.takeBand(b, bandBuf)
                        plotPoints(bandBuf, nb, mode, bandPaints[b])
                        if (nb > 0) fading = 90
                    }
                }
                1 -> { // RGB: 지금 소리의 주파수 균형 색
                    dotPaint.color = BandColor.fromRms(sc.bands[0], sc.bands[1], sc.bands[2])
                    plotPoints(pts, n, mode, dotPaint)
                }
                else -> { dotPaint.color = Col.LINE; plotPoints(pts, n, mode, dotPaint) }
            }
        }

        c.drawColor(Col.PANEL)
        val pad = 10f * d
        val pillH = if (isLarge) 30f * d else 0f   // 모드 버튼은 큰 패널에서만
        val meterW = (if (Prefs.sfCorr == 1) 52f else 30f) * d
        val areaL = pad + 6f * d
        val areaR = width - pad - meterW
        val areaT = pad
        val areaB = height - pad - pillH - (if (isLarge) 22f else 14f) * d
        val aw = areaR - areaL
        val ah = areaB - areaT

        // 표시 영역 (Polar: 2:1 반원, Lissajous: 정사각형)
        // 가운데 정렬, 가능한 한 크게
        if (mode == 2) {
            val s = min(aw, ah)
            plot.set(areaL + (aw - s) / 2, areaT + (ah - s) / 2, areaL + (aw + s) / 2, areaT + (ah + s) / 2)
        } else {
            val rad = min(aw / 2, ah - label.textSize - 6f * d)
            val top = areaT + (ah - rad - label.textSize - 6f * d) / 2
            plot.set(areaL + aw / 2 - rad, top, areaL + aw / 2 + rad, top + rad)
        }

        if (mode == 2) {
            c.drawRect(plot, frame)
            // 다이아몬드 = 풀스케일 경계 (MiniMeters Stereometer와 같은 모양)
            diamond.reset()
            diamond.moveTo(plot.centerX(), plot.top); diamond.lineTo(plot.right, plot.centerY())
            diamond.lineTo(plot.centerX(), plot.bottom); diamond.lineTo(plot.left, plot.centerY()); diamond.close()
            c.drawPath(diamond, safe)
            c.drawLine(plot.centerX(), plot.top, plot.centerX(), plot.bottom, safe)
            c.drawLine(plot.left, plot.centerY(), plot.right, plot.centerY(), safe)
            c.drawBitmap(bmp, null, plot, bmpPaint)
        } else {
            val cx = plot.centerX(); val cy = plot.bottom; val rad = plot.width() / 2
            r.set(cx - rad, cy - rad, cx + rad, cy + rad)
            c.drawArc(r, 180f, 180f, false, frame)
            c.drawLine(plot.left, cy, plot.right, cy, frame)
            val sx = rad * 0.70710678f
            c.drawLine(cx, cy, cx - sx, cy - sx, safe) // 45° 안전선
            c.drawLine(cx, cy, cx + sx, cy - sx, safe)
            if (mode == 0) c.drawBitmap(bmp, null, plot, bmpPaint)
            else { // Polar Level: 각도별 레벨을 천천히 줄어드는 외곽선으로 (회색 채움 + 흰 선)
                val polar = sf.polar
                val bins = minOf(polar.size, env.size)
                val fall = 1f - kotlin.math.exp(-dt / 0.6f)
                var any = false
                levelPath.reset(); levelPath.moveTo(cx, cy)
                for (b in 0 until bins) {
                    val lv = polar[b]
                    val db = if (lv > 1e-6f) 20f * kotlin.math.log10(lv) else -100f
                    val t = ((db + 60f) / 60f).coerceIn(0f, 1f)
                    env[b] = if (t >= env[b]) t else env[b] + (t - env[b]) * fall
                    if (env[b] > 0.002f) any = true
                    val len = env[b] * rad
                    val th = Math.PI * (b + 0.5) / bins
                    levelPath.lineTo(cx + (cos(th) * len).toFloat(), cy - (sin(th) * len).toFloat())
                }
                levelPath.close()
                if (any) { c.drawPath(levelPath, levelFill); c.drawPath(levelPath, levelLine); fading = max(fading, 2) }
            }
            c.drawText("L", plot.left, cy + label.textSize + 4f * d, label)
            c.drawText("R", plot.right - label.textSize * 0.6f, cy + label.textSize + 4f * d, label)
        }

        // 밸런스 (아래 초록 점)
        balS.step(sf.balance, dt)
        val bx = plot.centerX() + balS.value.coerceIn(-1f, 1f) * plot.width() / 2
        c.drawRect(bx - 2.5f * d, plot.bottom + 4f * d, bx + 2.5f * d, plot.bottom + 9f * d, marker)

        // 상관도 (오른쪽 세로 막대)
        corrS.step(sf.correlation, dt)
        val mx = width - pad - 15f * d
        val mTop = areaT + 8f * d; val mBot = areaB
        c.drawLine(mx, mTop, mx, mBot, frame)
        // 축 숫자 오른쪽 정렬
        c.drawText("+1", width - pad, mTop + label.textSize * 0.4f, labelR)
        c.drawText("0", width - pad, (mTop + mBot) / 2 + label.textSize * 0.35f, labelR)
        c.drawText("−1", width - pad, mBot + label.textSize * 0.35f, labelR)
        fun corrY(v: Float) = mTop + (1f - (v.coerceIn(-1f, 1f) + 1f) / 2f) * (mBot - mTop)
        val cyAll = corrY(corrS.value)
        marker.color = if (corrS.value < 0f) Col.RED else Col.GREEN
        c.drawRect(mx - 4f * d, cyAll - 2.5f * d, mx + 1f * d, cyAll + 2.5f * d, marker)
        if (Prefs.sfCorr == 1) { // Multi-Band: 저/중/고역 상관도 (빨강/초록/파랑)
            val bc3 = MeterModel.scope.bandCorr
            for (b in 0 until 3) {
                corrS3[b].step(bc3[b], dt)
                val x = mx - 8f * d - (2 - b) * 6f * d
                c.drawLine(x, mTop, x, mBot, frame)
                val yy = corrY(corrS3[b].value)
                marker.color = bandMarkColors[b]
                c.drawRect(x - 2.5f * d, yy - 2f * d, x + 2.5f * d, yy + 2f * d, marker)
            }
        }
        marker.color = Col.GREEN

        // 모드 버튼 (큰 패널에서만)
        if (!isLarge) { for (p in pills) p.setEmpty(); return }
        val names = arrayOf("Polar Sample", "Polar Level", "Lissajous")
        val pw = minOf((width - pad * 2) / 3f, 120f * d)
        pillText.fitTextSize("Polar Sample", pw - 12f * d, 13f * d, 8f * d)
        pillTextSel.textSize = pillText.textSize
        val px0 = (width - pw * 3) / 2
        val py0 = height - pad - pillH
        for (i in 0..2) {
            pills[i].set(px0 + i * pw, py0, px0 + (i + 1) * pw, py0 + pillH)
            c.drawRoundRect(pills[i], pillH / 2, pillH / 2, if (i == mode) pillSel else pillStroke)
            c.drawText(names[i], pills[i].centerX(), pills[i].centerY() + pillText.textSize * 0.35f, if (i == mode) pillTextSel else pillText)
        }
    }
}
