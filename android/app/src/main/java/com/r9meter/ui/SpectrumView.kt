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
 *  - 에너지 집중: 장기 평균(1/3 oct 스무딩)을 기울기 기준선(−3/−4.5/−6 dB/oct)에 맞춘 뒤,
 *    전체 평균보다 임계값(+9/+6/+4 dB) 이상 높고 1/6 옥타브 이상 이어지는 대역에 빨간 빛 띠.
 *    옵션 "기준선 표시"로 장기 평균 곡선과 임계선을 함께 볼 수 있음
 *  - 손가락을 대면 그 지점의 주파수 · 음이름 · dB 말풍선
 *  - 패널이 충분히 높으면 아래에 워터폴 (주파수 가로, 시간 ↓)
 * 계산(FFT 크기, 창, 오버랩, 평균)은 PC에서 함.
 */
class SpectrumView(ctx: Context, private val onOptions: () -> Unit) : MeterView(ctx) {
    override val title = "Spectrum"
    private val plotBg = Paints.fill(Col.PLOT)
    private val grid = Paints.stroke(Col.GRID, 1f * d)
    private val minorGrid = Paints.stroke(0xFF202327.toInt(), 1f * d)
    private val tickText = Paints.text(Col.TICK, 10.5f * d)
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
    private val waterfall = ScrollImage(160)
    private val tooltip = Tooltip(d)
    private val cursor = Paints.stroke(0x80FFFFFF.toInt(), 1f * d)
    private val refLine = Paints.dashed(Col.RED, 1.2f * d)
    private val avgLine = Paints.stroke(0x80FFB0BC.toInt(), 1.2f * d)
    private var avgSm = FloatArray(0)
    private var flag = BooleanArray(0)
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
        val wf = showWaterfall() && MeterModel.spectrogram.total != lastSgTotal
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
        val specBottom = if (wfOn) top + (height - pad * 2) * 0.58f else height - pad - freqText.textSize - 6f * d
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
        val major = when { dbLo <= -120f -> if (ph < 140f * d) 40f else 20f; ph < 110f * d -> 20f; else -> 10f }
        var db = 0f
        while (db >= dbLo - 0.1f) {
            val y = yOf(db)
            val isMajor = abs(db % major) < 0.1f
            c.drawLine(left, y, right, y, if (isMajor) grid else minorGrid)
            if (isMajor) c.drawText(Fmt.neg(db.toInt()), right + 5f * d, y + tickText.textSize * 0.35f, tickText)
            db -= major / 2f
        }
        // 주파수 눈금
        for (f in MINOR) { if (f > fMax) break; val x = xOf(f); c.drawLine(x, top, x, specBottom, minorGrid) }
        val labelY = specBottom + freqText.textSize + 4f * d
        for (f in FREQS) {
            if (f > fMax) break
            val x = xOf(f)
            c.drawLine(x, top, x, specBottom, grid)
            c.drawText(Fmt.freq(f), x, labelY, freqText)
        }

        // dB 범위 버튼
        val label = when (Prefs.specRange) { 0 -> "60 dB"; 1 -> "90 dB"; else -> "120 dB" }
        val pw0 = pillText.measureText("120 dB") + 14f * d
        pill.set(right - pw0 - 4f * d, top + 4f * d, right - 4f * d, top + 4f * d + pillText.textSize + 10f * d)
        if (wfOn) drawWaterfall(c, left, right, labelY + 6f * d, height - pad, ::xOf)

        if (frame != null && frame.n > 0) drawSpectrum(c, frame, left, top, right, specBottom, dbLo, ::xOf, ::yOf)

        c.drawRoundRect(pill, 6f * d, 6f * d, pillBg)
        c.drawText(label, pill.centerX(), pill.centerY() + pillText.textSize * 0.35f, pillText)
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
        waterfall.setPalette(3, -100f)   // 테마 컬러맵
        waterfall.ingest(1)
        lastSgTotal = sg.total
        r.set(left, top, right, bottom); c.drawRect(r, plotBg)
        if (waterfall.bins == 0) return
        c.save()
        c.clipRect(left, top, right, bottom)
        waterfall.draw(c, xOf(sg.fMin), top, xOf(sg.fMax), bottom)
        c.restore()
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
        val avgA = 1f - exp(-dt / when (Prefs.specEnergySec) { 0 -> 1f; 2 -> 10f; else -> 3f })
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
        if (shaderKey != top * 7f + bottom) {
            shaderKey = top * 7f + bottom
            val lc = Col.LINE and 0xFFFFFF
            area.shader = if (Themes.spectrumStyle == 1) Themes.verticalShader(top, bottom, 0.12f, 235)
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
        if (Prefs.specEnergyLevel > 0 || Prefs.specEnergyRef) drawEnergy(c, n, linear, top, bottom, dbLo, ppo, yOf)
        if (linear) {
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
     * 에너지 집중 판정
     *  1) 장기 평균(avg)을 1/3 옥타브로 한 번 더 스무딩 (빈 하나짜리 튐 무시)
     *  2) 기울기 보정: v = avgSm + tilt·log2(f/1k)  → 기울기대로 떨어지는 스펙트럼이면 평평해짐
     *  3) 기준 = v의 평균 (봉우리에 끌려가지 않게 2단계)
     *  4) v − 기준 > 임계값 이고 1/6 옥타브 이상 이어지면 표시
     */
    private fun drawEnergy(c: Canvas, n: Int, linear: Boolean, top: Float, bottom: Float, dbLo: Float, ppo: Float, yOf: (Float) -> Float) {
        val tiltBase = when (Prefs.specTilt) { 0 -> 3f; 2 -> 6f; else -> 4.5f }
        val slope = if (linear) tiltBase else tiltBase - 3f   // 밴드는 대역폭만큼 +3 dB/oct
        val thr = when (Prefs.specEnergyLevel) { 3 -> 4f; 2 -> 6f; else -> 9f }
        if (avgSm.size != n) { avgSm = FloatArray(n); flag = BooleanArray(n) }
        val half = if (linear) max(1, (ppo / 6f).toInt()) else 0
        for (k in 0 until n) {
            if (half == 0) { avgSm[k] = avg[k]; continue }
            val a = max(0, k - half); val b = minOf(n, k + half + 1)
            var s = 0f; for (i in a until b) s += avg[i]
            avgSm[k] = s / (b - a)
        }
        fun ok(k: Int) = freqs[k] in 40f..16000f && avgSm[k] > dbLo + 3f
        var sum = 0f; var cnt = 0
        for (k in 0 until n) if (ok(k)) { sum += avgSm[k] + slope * log2(freqs[k] / 1000f); cnt++ }
        if (cnt < 4) return
        val m1 = sum / cnt
        sum = 0f; cnt = 0
        for (k in 0 until n) if (ok(k)) { val v = avgSm[k] + slope * log2(freqs[k] / 1000f); if (v < m1 + 6f) { sum += v; cnt++ } }
        if (cnt < 4) return
        val ref = sum / cnt

        if (Prefs.specEnergyRef) {   // 기준선(임계선)과 장기 평균 곡선
            path.reset()
            for (k in 0 until n) { val y = yOf(ref + thr - slope * log2(freqs[k] / 1000f)); if (k == 0) path.moveTo(xs[k], y) else path.lineTo(xs[k], y) }
            c.drawPath(path, refLine)
            path.reset()
            for (k in 0 until n) { val y = yOf(avgSm[k]); if (k == 0) path.moveTo(xs[k], y) else path.lineTo(xs[k], y) }
            c.drawPath(path, avgLine)
        }
        if (Prefs.specEnergyLevel == 0) return

        for (k in 0 until n) flag[k] = freqs[k] >= 30f && avgSm[k] > dbLo + 3f &&
            avgSm[k] + slope * log2(freqs[k] / 1000f) - ref > thr
        // 1/6 옥타브보다 짧은 구간은 지움
        val minRun = if (linear) max(2, (ppo / 6f).toInt()) else 1
        var k = 0
        while (k < n) {
            if (!flag[k]) { k++; continue }
            var e = k; while (e < n && flag[e]) e++
            if (e - k < minRun) for (i in k until e) flag[i] = false
            k = e
        }
        for (i in 0 until n) {
            if (!flag[i]) continue
            val excess = avgSm[i] + slope * log2(freqs[i] / 1000f) - ref - thr
            glow.alpha = (50 + 100 * (excess / 6f).coerceIn(0f, 1f)).toInt()
            val x0 = if (i > 0) (xs[i - 1] + xs[i]) / 2 else xs[i]
            val x1 = if (i < n - 1) (xs[i] + xs[i + 1]) / 2 else xs[i]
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
