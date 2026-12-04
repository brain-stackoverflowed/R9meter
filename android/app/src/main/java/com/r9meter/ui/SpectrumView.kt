package com.r9meter.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import com.r9meter.model.MeterModel
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow

/**
 * Spectrum (Insight 2 + Pro-Q 느낌):
 *  - Linear(로그 간격 선) / 1/3 Octave / Octave / Critical Bands(막대)
 *  - 오른쪽 위 dB 범위 버튼: 60 / 90 / 120 dB 순환
 *  - 옥타브 스무딩 (없음, 1/12, 1/6, 1/3), 회색 그라데이션 채움 + 흰 선, 피크홀드(선택)
 *  - 표시 기울기(Tilt): Pro-Q 기본과 같은 4.5 dB/oct (1 kHz 기준)
 *  - 레조넌스: 장기 평균이 주변 1옥타브 평균보다 임계값 이상 튀어나온 좁은 피크에 빨간 띠
 *  - 스타일: 선+그라데이션 / 컬러맵 채움 / Color Bars (레벨별 색 막대)
 *  - 손가락을 대면 그 지점의 주파수 · 음이름 · dB 말풍선
 *  - 패널이 충분히 높으면 아래에 워터폴 (주파수 가로, 시간 ↓)
 * 계산(FFT 크기, 창, 오버랩, 평균)은 PC에서 함.
 */
class SpectrumView(ctx: Context, private val onOptions: () -> Unit) : MeterView(ctx) {
    override val title = "Spectrum"
    private val plotBg = Paints.fill(Col.PLOT)
    private val grid = Paints.stroke(Col.GRID, 1f * d)
    private val minorGrid = Paints.stroke(0xFF202327.toInt(), 1f * d)
    private val tickText = Paints.text(Col.TICK, 10.5f * d, align = Paint.Align.RIGHT)  // 축 숫자 오른쪽 정렬
    private val freqText = Paints.text(Col.TICK, 10.5f * d, align = Paint.Align.CENTER)
    private val line = Paints.stroke(Col.LINE, 1.4f * d)
    private val area = Paints.fill(0xFFFFFFFF.toInt())
    private val peakLine = Paints.stroke(0xFF7A7D82.toInt(), 1f * d)
    private val bar = Paints.fill(0xFFB9BCC0.toInt())
    private val glow = Paints.fill(Col.RED)
    private val pillBg = Paints.fill(Col.BUTTON)
    private val pillText = Paints.text(Col.TEXT, 11f * d, Paints.bold, Paint.Align.CENTER)
    private val path = Path()
    private val fillPath = Path()
    private val r = RectF()
    private val pill = RectF()
    private val waterfall = ScrollImage()
    private val wfGrid = Paints.stroke(0x38FFFFFF, 1f * d)
    private var wfScrolling = false
    private val tooltip = Tooltip(d)
    private val cursor = Paints.stroke(0x80FFFFFF.toInt(), 1f * d)
    private val refLine = Paints.dashed(Col.RED, 1.2f * d)
    private val avgLine = Paints.stroke(0x80FFB0BC.toInt(), 1.2f * d)
    private var base = FloatArray(0)
    private var csum = DoubleArray(0)
    private var touchX = -1f
    private var plotL = 0f; private var plotT = 0f; private var plotR = 0f; private var plotB = 0f

    private var disp = FloatArray(0)
    private var sm = FloatArray(0)
    private var avg = FloatArray(0)
    private var pw = DoubleArray(0)
    private var peak = FloatArray(0)
    private var peakAt = LongArray(0)
    private var freqs = FloatArray(0)
    private var lastType = -1
    private var lastSeq = -1L
    private var lastSgTotal = -1L
    private var animating = false
    private var xs = FloatArray(0)
    private var xsKey = 0f
    private var shaderKey = 0f

    override fun showOptions() = onOptions()
    override fun needsRedraw(): Boolean {
        val wf = showWaterfall() && (MeterModel.spectrogram.total != lastSgTotal || wfScrolling)
        return MeterModel.spectrumSeq != lastSeq || animating || wf || layoutOrPrefsChanged()
    }

    private fun showWaterfall() = Prefs.specWaterfall && height >= 260f * d

    private var pillDown = false
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pillDown = pill.contains(e.x, e.y)
                if (pillDown) return true
                if (e.x < plotL || e.x > plotR || e.y < plotT || e.y > plotB) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                touchX = e.x; invalidate()
            }
            MotionEvent.ACTION_MOVE -> if (!pillDown) { touchX = e.x.coerceIn(plotL, plotR); invalidate() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pillDown && e.actionMasked == MotionEvent.ACTION_UP && pill.contains(e.x, e.y)) Prefs.specRange = (Prefs.specRange + 1) % 3
                pillDown = false; touchX = -1f
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
            }
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        lastSeq = MeterModel.spectrumSeq
        c.drawColor(Col.PANEL)
        val pad = 8f * d
        val left = pad
        val right = width - pad - 30f * d
        val top = pad
        val wfOn = showWaterfall()
        // 워터폴이 있으면 그래프는 가로로 넓은 비율(높이 ≈ 폭의 절반)로 줄이고 나머지를 워터폴에
        val specBottom = if (wfOn) top + ((right - left) * 0.5f).coerceIn(110f * d, (height - pad * 2) * 0.58f)
            else height - pad - freqText.textSize - 6f * d
        r.set(left, top, right, specBottom); c.drawRect(r, plotBg)
        plotL = left; plotT = top; plotR = right; plotB = specBottom

        val dbHi = 0f
        val dbLo = when (Prefs.specRange) { 0 -> -60f; 1 -> -90f; else -> -120f }
        fun yOf(db: Float) = specBottom - ((db - dbLo) / (dbHi - dbLo)).coerceIn(0f, 1f) * (specBottom - top)
        val frame = MeterModel.spectrum
        val fMin = 20f
        val fMax = frame?.fMax ?: 20000f
        val lnMin = ln(fMin); val lnSpan = ln(fMax) - lnMin
        fun xOf(f: Float) = left + ((ln(f) - lnMin) / lnSpan).coerceIn(0f, 1f) * (right - left)

        // dB 눈금 (오른쪽)
        val ph = specBottom - top
        val major = when { isSmall -> -dbLo / 2f; dbLo <= -120f -> if (ph < 140f * d) 40f else 20f; ph < 110f * d -> 20f; else -> 10f }
        var db = 0f
        while (db >= dbLo - 0.1f) {
            val y = yOf(db)
            val isMajor = abs(db % major) < 0.1f
            c.drawLine(left, y, right, y, if (isMajor) grid else minorGrid)
            if (isMajor) c.drawText(Fmt.neg(db.toInt()), width - pad, y + tickText.textSize * 0.35f, tickText)
            db -= major / 2f
        }
        // 주파수 눈금
        for (f in MINOR) { if (f > fMax) break; val x = xOf(f); c.drawLine(x, top, x, specBottom, minorGrid) }
        val labelY = specBottom + freqText.textSize + 4f * d
        for (f in FREQS) {
            if (f > fMax) break
            val x = xOf(f)
            c.drawLine(x, top, x, specBottom, grid)
            // 작은 패널: 100 · 1k · 10k만
            if (!isSmall || f == 100f || f == 1000f || f == 10000f) c.drawText(Fmt.freq(f), x, labelY, freqText)
        }

        // dB 범위 버튼
        val label = when (Prefs.specRange) { 0 -> "60 dB"; 1 -> "90 dB"; else -> "120 dB" }
        val pw0 = pillText.measureText("120 dB") + 14f * d
        // dB 범위 버튼은 큰 패널에서만 (작은·중간은 데이터만)
        if (isLarge) pill.set(right - pw0 - 4f * d, top + 4f * d, right - 4f * d, top + 4f * d + pillText.textSize + 10f * d)
        else pill.setEmpty()
        if (wfOn) drawWaterfall(c, left, right, labelY + 6f * d, height - pad, ::xOf)

        if (frame != null && frame.n > 0) drawSpectrum(c, frame, left, top, right, specBottom, dbLo, ::xOf, ::yOf)

        if (!pill.isEmpty) {
            c.drawRoundRect(pill, 6f * d, 6f * d, pillBg)
            c.drawText(label, pill.centerX(), pill.centerY() + pillText.textSize * 0.35f, pillText)
        }
        if (touchX >= 0f && frame != null && frame.n > 0 && sm.size == frame.n) drawTouch(c, frame.n, top, specBottom, yOf = { yOf(it) })
    }

    /** 손가락 위치: 가장 가까운 점의 주파수 · 음이름 · dB */
    private fun drawTouch(c: Canvas, n: Int, top: Float, bottom: Float, yOf: (Float) -> Float) {
        var k = 0; var best = Float.MAX_VALUE
        for (i in 0 until n) { val dx = abs(xs[i] - touchX); if (dx < best) { best = dx; k = i } }
        val f = freqs[k]
        val x = xs[k]; val y = yOf(sm[k])
        c.drawLine(x, top, x, bottom, cursor)
        c.drawCircle(x, y, 3.5f * d, line)
        val fTxt = if (f >= 1000f) String.format(java.util.Locale.US, "%.2f kHz", f / 1000f) else String.format(java.util.Locale.US, "%.0f Hz", f)
        tooltip.draw(c, x, y, "$fTxt · ${noteName(f)} · ${Fmt.lufs(sm[k])} dB", width, height)
    }

    private fun noteName(f: Float): String {
        if (f <= 0f) return ""
        val midi = 69.0 + 12.0 * kotlin.math.ln(f / 440.0) / kotlin.math.ln(2.0)
        val m = Math.round(midi).toInt()
        val cents = Math.round((midi - m) * 100).toInt()
        val name = NOTES[((m % 12) + 12) % 12] + (m / 12 - 1)
        return if (cents == 0) name else String.format(java.util.Locale.US, "%s %+d¢", name, cents).replace('-', '−')
    }

    private fun drawWaterfall(c: Canvas, left: Float, right: Float, top: Float, bottom: Float, xOf: (Float) -> Float) {
        val sg = MeterModel.spectrogram
        val x0 = Math.round(xOf(sg.fMin)).toFloat()
        val x1 = Math.round(xOf(sg.fMax)).toFloat()
        waterfall.configure((x1 - x0).toInt(), (bottom - top).toInt())   // 화면 픽셀 1:1
        waterfall.setPalette(3, -100f, -12f)   // 테마 컬러맵
        waterfall.ingest(1)
        waterfall.setTilt(when (Prefs.specTiltDisp) { 1 -> 3f; 2 -> 4.5f; 3 -> 6f; else -> 0f }, sg.fMin, sg.fMax)
        lastSgTotal = sg.total
        r.set(left, top, right, bottom); c.drawRect(r, plotBg)
        if (waterfall.bins == 0) return
        val off = waterfall.smoothOffset(frameDt)
        wfScrolling = off > 0.01f
        val vis = waterfall.visibleRows(bottom - top)
        c.save()
        c.clipRect(left, top, right, bottom)
        c.translate(0f, -off * waterfall.rowPx)
        waterfall.draw(c, x0, Math.round(top).toFloat(), vis + 4)
        c.restore()
        // 오른쪽 시간축 (위 = 지금)
        val total = vis * waterfall.rowSeconds
        val step = when { total > 40f -> 10f; total > 16f -> 4f; total > 8f -> 2f; else -> 1f }
        c.drawText("0s", width - 8f * d, top + tickText.textSize, tickText)
        var t = step
        while (t < total) {
            val y = top + t / total * (bottom - top)
            c.drawLine(left, y, right, y, wfGrid)   // 시간 눈금선 (워터폴 위)
            c.drawText("−${t.toInt()}s", width - 8f * d, y + tickText.textSize * 0.35f, tickText)
            t += step
        }
    }

    private fun drawSpectrum(
        c: Canvas, frame: com.r9meter.model.SpectrumFrame, left: Float, top: Float, right: Float, bottom: Float,
        dbLo: Float, xOf: (Float) -> Float, yOf: (Float) -> Float,
    ) {
        val n = frame.n
        if (disp.size != n || lastType != frame.type) {
            disp = frame.db.copyOf(n); sm = FloatArray(n); avg = frame.db.copyOf(n); pw = DoubleArray(n + 1)
            peak = frame.db.copyOf(n); peakAt = LongArray(n); freqs = FloatArray(n); lastType = frame.type
            xsKey = 0f
        }
        // 부드럽게: 상승 빠르게, 하강 천천히 (데이터 20Hz → 화면 30Hz)
        val dt = frameDt
        val upA = 1f - exp(-dt / 0.02f)
        val downA = 1f - exp(-dt / 0.09f)
        val avgA = 1f - exp(-dt / when (Prefs.resSec) { 0 -> 0.5f; 2 -> 3f; else -> 1f })
        var moving = false
        for (k in 0 until n) {
            val t = frame.db[k]
            val dd = t - disp[k]
            if (abs(dd) > 0.05f) { disp[k] += dd * (if (dd > 0) upA else downA); moving = true } else disp[k] = t
        }

        // 옥타브 스무딩 (Linear만, 전력 평균)
        val linear = frame.type == 0
        val frac = when (Prefs.specSmooth) { 1 -> 1f / 12f; 2 -> 1f / 6f; 3 -> 1f / 3f; else -> 0f }
        val ppo = if (linear && n > 1) (n - 1) / log2(frame.fMax / frame.fMin) else 0f
        val half = (ppo * frac / 2f).toInt()
        if (half > 0) {
            pw[0] = 0.0
            for (k in 0 until n) pw[k + 1] = pw[k] + 10.0.pow(max(disp[k], -150f) / 10.0)
            for (k in 0 until n) {
                val a = max(0, k - half); val b = minOf(n, k + half + 1)
                sm[k] = (10.0 * log10(max(1e-15, (pw[b] - pw[a]) / (b - a)))).toFloat()
            }
        } else System.arraycopy(disp, 0, sm, 0, n)

        // 점별 x와 주파수 (크기·범위가 바뀔 때만)
        val key = right * 31f + frame.fMax + n + frame.type * 7f
        if (xs.size != n || xsKey != key) {
            xsKey = key
            val ratio = (frame.fMax / frame.fMin).toDouble()
            xs = FloatArray(n)
            for (k in 0 until n) {
                freqs[k] = if (linear) frame.fMin * ratio.pow(k.toDouble() / max(1, n - 1)).toFloat() else frame.centers[k]
                xs[k] = xOf(freqs[k])
            }
        }
        // 표시 기울기 (Pro-Q와 같은 방식, 1 kHz 기준) — 이후 모든 표시·판정은 기울인 값으로
        val tilt = when (Prefs.specTiltDisp) { 1 -> 3f; 2 -> 4.5f; 3 -> 6f; else -> 0f }
        if (tilt != 0f) for (k in 0 until n) sm[k] += tilt * log2(freqs[k] / 1000f)

        val style = if (Prefs.specStyle >= 0) Prefs.specStyle else Themes.spectrumStyle
        if (shaderKey != top * 7f + bottom + style * 100000f) {
            shaderKey = top * 7f + bottom + style * 100000f
            val lc = Col.LINE and 0xFFFFFF
            area.shader = if (style == 1) Themes.verticalShader(top, bottom, 0.12f, 235)
                else LinearGradient(0f, top, 0f, bottom, 0x50000000 or lc, 0x06000000 or lc, Shader.TileMode.CLAMP)
            val rc = Col.RED and 0xFFFFFF
            glow.shader = LinearGradient(0f, top, 0f, bottom, rc, (0xFF shl 24) or rc, Shader.TileMode.CLAMP)
        }

        // 피크홀드
        val holdMs = Prefs.peakHoldMs[Prefs.specPeakIdx.coerceIn(0, 5)]
        val now = System.nanoTime() / 1_000_000
        for (k in 0 until n) {
            if (sm[k] >= peak[k]) { peak[k] = sm[k]; peakAt[k] = now }
            else if (holdMs != Long.MAX_VALUE && now - peakAt[k] > holdMs) { peak[k] = max(sm[k], peak[k] - 30f * dt); moving = true }
            avg[k] += (max(sm[k], dbLo) - avg[k]) * avgA
        }
        animating = moving

        c.save()
        c.clipRect(left, top, right, bottom)
        if (linear && (Prefs.resLevel > 0 || Prefs.resRef)) drawResonance(c, n, top, bottom, dbLo, ppo, yOf)
        if (linear && style == 2) {
            // Color Bars (MiniMeters): 주파수마다 막대, 색 = 그 높이의 레벨을 컬러맵으로
            for (k in 0 until n) {
                val x0 = if (k > 0) (xs[k - 1] + xs[k]) / 2 else xs[k]
                val x1 = if (k < n - 1) (xs[k] + xs[k + 1]) / 2 else xs[k]
                val t = ((sm[k] - dbLo) / -dbLo).coerceIn(0f, 1f)
                bar.shader = null
                bar.color = Themes.mapColor(0.08f + 0.92f * t)
                r.set(x0, yOf(sm[k]), x1 + 0.6f, bottom); c.drawRect(r, bar)
            }
            path.reset()
            for (k in 0 until n) if (k == 0) path.moveTo(xs[k], yOf(sm[k])) else path.lineTo(xs[k], yOf(sm[k]))
            line.alpha = 170; c.drawPath(path, line); line.alpha = 255
            if (Prefs.specShowPeak) {
                path.reset()
                for (k in 0 until n) if (k == 0) path.moveTo(xs[k], yOf(peak[k])) else path.lineTo(xs[k], yOf(peak[k]))
                c.drawPath(path, peakLine)
            }
        } else if (linear) {
            path.reset(); fillPath.reset()
            for (k in 0 until n) {
                val x = xs[k]; val y = yOf(sm[k])
                if (k == 0) { path.moveTo(x, y); fillPath.moveTo(x, bottom); fillPath.lineTo(x, y) } else { path.lineTo(x, y); fillPath.lineTo(x, y) }
            }
            fillPath.lineTo(xs[n - 1], bottom); fillPath.close()
            c.drawPath(fillPath, area)
            c.drawPath(path, line)
            if (Prefs.specShowPeak) {
                path.reset()
                for (k in 0 until n) if (k == 0) path.moveTo(xs[k], yOf(peak[k])) else path.lineTo(xs[k], yOf(peak[k]))
                c.drawPath(path, peakLine)
            }
        } else {
            val bw = when (frame.type) { 1 -> 1.122f; 2 -> 1.414f; else -> 1.12f }
            for (k in 0 until n) {
                val x0 = xOf(freqs[k] / bw) + 1.5f * d
                val x1 = xOf(freqs[k] * bw) - 1.5f * d
                r.set(x0, yOf(sm[k]), max(x0 + 1f, x1), bottom); c.drawRect(r, bar)
                if (Prefs.specShowPeak) { val py = yOf(peak[k]); c.drawLine(x0, py, x1, py, line) }
            }
        }
        c.restore()
    }

    /**
     * 레조넌스 표시 (Pro-Q처럼 주변보다 튀어나온 좁은 피크)
     *  1) 장기 평균 avg (0.5/1/3 초)
     *  2) 기준선 = 주변 1옥타브(±½ oct) 평균
     *  3) avg − 기준선 > 임계값(+8/+6/+4 dB) 인 곳 = 레조넌스 → 빨간 세로 띠 (튀어나온 만큼 진하게)
     *  넓게 솟은 대역은 기준선도 함께 올라가므로 표시되지 않음
     */
    private fun drawResonance(c: Canvas, n: Int, top: Float, bottom: Float, dbLo: Float, ppo: Float, yOf: (Float) -> Float) {
        val thr = when (Prefs.resLevel) { 1 -> 8f; 3 -> 4f; else -> 6f }
        if (base.size != n) { base = FloatArray(n); csum = DoubleArray(n + 1) }
        val half = max(2, (ppo / 2f).toInt())
        csum[0] = 0.0
        for (k in 0 until n) csum[k + 1] = csum[k] + avg[k]
        for (k in 0 until n) {
            val a = max(0, k - half); val b = minOf(n, k + half + 1)
            base[k] = ((csum[b] - csum[a]) / (b - a)).toFloat()
        }
        if (Prefs.resRef) {
            path.reset()
            for (k in 0 until n) { val y = yOf(base[k] + thr); if (k == 0) path.moveTo(xs[k], y) else path.lineTo(xs[k], y) }
            c.drawPath(path, refLine)
            path.reset()
            for (k in 0 until n) { val y = yOf(avg[k]); if (k == 0) path.moveTo(xs[k], y) else path.lineTo(xs[k], y) }
            c.drawPath(path, avgLine)
        }
        if (Prefs.resLevel == 0) return
        for (k in 1 until n - 1) {
            if (freqs[k] < 30f || avg[k] < dbLo + 12f) continue
            val prom = avg[k] - base[k] - thr
            if (prom <= 0f) continue
            glow.alpha = (60 + 120 * (prom / 6f).coerceIn(0f, 1f)).toInt()
            val x0 = (xs[k - 1] + xs[k]) / 2
            val x1 = (xs[k] + xs[k + 1]) / 2
            r.set(x0, top, x1 + 0.5f, bottom)
            c.drawRect(r, glow)
        }
    }

    companion object {
        private val FREQS = floatArrayOf(50f, 100f, 200f, 500f, 1000f, 2000f, 5000f, 10000f)
        private val NOTES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
        private val MINOR = floatArrayOf(20f, 30f, 40f, 60f, 70f, 80f, 90f, 300f, 400f, 600f, 700f, 800f, 900f,
            3000f, 4000f, 6000f, 7000f, 8000f, 9000f, 20000f)
    }
}
