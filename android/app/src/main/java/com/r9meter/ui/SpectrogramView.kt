package com.r9meter.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import com.r9meter.model.MeterModel
import java.util.Locale
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Spectrogram (Insight 2 스타일)
 *  2D: 기본은 주파수 가로 / 시간 ↓ (최신이 위). 옵션으로 주파수 세로 / 시간 →.
 *      손가락을 대면 그 지점의 주파수 · 시간 · dB 말풍선.
 *  3D: 회색 높이 메시 (drawVertices, 뒤→앞 순서). 카메라 버튼 5개, 드래그로 회전, 핀치로 확대.
 *  색: Grayscale / Hot / Ice · 속도: Max Info / Fast / Medium / Slow
 */
class SpectrogramView(ctx: Context, private val onOptions: () -> Unit) : MeterView(ctx) {
    override val title = "Spectrogram"
    private val image = ScrollImage()

    private val plotBg = Paints.fill(Col.PLOT)
    private val tickText = Paints.text(Col.TICK, 10.5f * d, align = Paint.Align.RIGHT)  // 축 숫자 오른쪽 정렬
    private val timeGrid = Paints.stroke(0x38FFFFFF, 1f * d)
    private val tickCenter = Paints.text(Col.TICK, 10.5f * d, align = Paint.Align.CENTER)
    private val grid = Paints.stroke(0x40FFFFFF, 1f * d)
    private val pillBg = Paints.fill(Col.BUTTON)
    private val pillOn = Paints.fill(0xFF4A4D52.toInt())
    private val pillText = Paints.text(Col.TEXT, 11f * d, Paints.bold, Paint.Align.CENTER)
    private val meshPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tooltip = Tooltip(d)
    private val r = RectF()
    private val modePill = RectF()
    private val camPills = Array(5) { RectF() }

    // 플롯 영역 (터치 계산용)
    private var pl = 0f; private var pt = 0f; private var pr = 0f; private var pb = 0f
    private var touchX = -1f; private var touchY = -1f
    private var dirty = true
    private var lastTotal = -1L

    // 3D 카메라
    private var yaw = 0f
    private var pitch = 0f
    private var camKey = -1
    private var zoomMul = 1f
    private var dragX = 0f; private var dragY = 0f
    private var dragging = false

    // 3D 메시 버퍼 (크기 바뀔 때만 다시 만듦)
    private var nx = 0; private var nz = 0
    private var verts = FloatArray(0)
    private var colors = IntArray(0)
    private var vals = FloatArray(0)
    private var indices = ShortArray(0)
    private var indexKey = -1

    private val scale = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(det: ScaleGestureDetector): Boolean {
            zoomMul = (zoomMul * det.scaleFactor).coerceIn(0.4f, 3f); dirty = true; return true
        }
    })

    override fun showOptions() = onOptions()
    override fun needsRedraw() = dirty || scrolling || MeterModel.spectrogram.total != lastTotal || layoutOrPrefsChanged()

    private var scrolling = false
    private fun scrollOffset(): Float {
        val off = image.smoothOffset(frameDt)
        scrolling = off > 0.01f
        return off
    }

    private fun speed() = when (Prefs.sgSpeed) { 1 -> 2; 2 -> 4; 3 -> 8; else -> 1 }
    private fun floorDb() = when (Prefs.sgFloor) { 0 -> -80f; 2 -> -120f; else -> -100f }
    private fun topDb() = when (Prefs.sgTop) { 0 -> 0f; 2 -> -24f; 3 -> -36f; else -> -12f }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = e.x; val y = e.y
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            if (modePill.contains(x, y)) { Prefs.sgMode = 1 - Prefs.sgMode; dirty = true; return false }
            if (Prefs.sgMode == 1) for (i in 0 until 5) if (camPills[i].contains(x, y)) {
                Prefs.sgCamera = i; camKey = -1; zoomMul = 1f; dirty = true; return false
            }
            if (x < pl || x > pr || y < pt || y > pb) return false
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        if (Prefs.sgMode == 1) {
            scale.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dragX = x; dragY = y; dragging = true }
                MotionEvent.ACTION_POINTER_DOWN -> dragging = false
                MotionEvent.ACTION_MOVE -> if (dragging && e.pointerCount == 1) {
                    yaw += (x - dragX) / (200f * d)
                    pitch = (pitch + (y - dragY) / (300f * d)).coerceIn(0.05f, 1.35f)
                    dragX = x; dragY = y; dirty = true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { dragging = false; parent?.requestDisallowInterceptTouchEvent(false) }
            }
        } else {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> { touchX = x; touchY = y; dirty = true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    touchX = -1f; dirty = true; parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        dirty = false
        c.drawColor(Col.PANEL)
        if (Prefs.sgMode == 1) draw3D(c) else draw2D(c)
        lastTotal = MeterModel.spectrogram.total

        // 2D/3D 버튼 (오른쪽 위) — 큰 패널에서만
        if (isLarge) {
            val mw = pillText.measureText("3D") + 18f * d
            modePill.set(width - 8f * d - mw, 6f * d, width - 8f * d, 6f * d + pillText.textSize + 10f * d)
            c.drawRoundRect(modePill, 6f * d, 6f * d, pillBg)
            c.drawText(if (Prefs.sgMode == 1) "2D" else "3D", modePill.centerX(), modePill.centerY() + pillText.textSize * 0.35f, pillText)
        } else modePill.setEmpty()
    }

    private fun feed() {
        image.setPalette(Prefs.sgColor, floorDb(), topDb())
        image.ingest(speed())
        val sg0 = MeterModel.spectrogram
        image.setTilt(when (Prefs.sgTilt) { 1 -> 3f; 2 -> 4.5f; 3 -> 6f; else -> 0f }, sg0.fMin, sg0.fMax)
    }

    // ───────── 2D ─────────
    private fun draw2D(c: Canvas) {
        val pad = 8f * d
        val vertical = Prefs.sgOrient == 1
        pl = Math.round(pad).toFloat(); pt = Math.round(if (isLarge) pad + pillText.textSize + 14f * d else pad).toFloat()
        pr = Math.round(width - pad - 30f * d).toFloat()
        pb = Math.round(height - pad - tickCenter.textSize - 6f * d).toFloat()
        if (pb - pt < 20f * d) return
        // 화면 픽셀 1:1 (가로 = 주파수 축 픽셀, 세로 = 시간 축 픽셀)
        val freqLen = if (!vertical) pr - pl else pb - pt
        val timeLen = if (!vertical) pb - pt else pr - pl
        image.configure(freqLen.toInt(), timeLen.toInt())
        feed()
        val vis = image.visibleRows(timeLen)
        r.set(pl, pt, pr, pb); c.drawRect(r, plotBg)
        val sg = MeterModel.spectrogram
        val lnMin = ln(sg.fMin); val lnSpan = ln(sg.fMax) - lnMin
        val rowSec = image.rowSeconds
        val totalSec = vis * rowSec

        val off = scrollOffset()
        if (!vertical) {
            c.save(); c.clipRect(pl, pt, pr, pb); c.translate(0f, -off * image.rowPx)
            image.draw(c, pl, pt, vis + 4)
            c.restore()
            for (f in FREQS) {
                if (f > sg.fMax) break
                val x = pl + (ln(f) - lnMin) / lnSpan * (pr - pl)
                c.drawLine(x, pt, x, pb, grid)
                c.drawText(Fmt.freq(f), x, height - pad, tickCenter)
            }
            drawTimeTicks(c, totalSec) { frac -> pt + frac * vis * image.rowPx }
        } else {
            c.save()
            c.clipRect(pl, pt, pr, pb)
            c.translate(pr, pb); c.rotate(-90f); c.scale(1f, -1f)
            c.translate(0f, -off * image.rowPx)
            image.draw(c, 0f, 0f, vis + 4)
            c.restore()
            for (f in FREQS) {
                if (f > sg.fMax) break
                val y = pb - (ln(f) - lnMin) / lnSpan * (pb - pt)
                c.drawLine(pl, y, pr, y, grid)
                c.drawText(Fmt.freq(f), width - 8f * d, y + tickText.textSize * 0.35f, tickText)
            }
            drawTimeTicks(c, totalSec, horizontal = true) { frac -> pr - frac * vis * image.rowPx }
        }

        // 손가락 위치 말풍선 (Spectrogram 전용)
        if (touchX >= 0f && image.bins > 0) {
            val tx = touchX.coerceIn(pl, pr); val ty = touchY.coerceIn(pt, pb)
            val fFrac: Float; val tFrac: Float
            if (!vertical) { fFrac = (tx - pl) / (pr - pl); tFrac = (ty - pt) / (pb - pt) }
            else { fFrac = (pb - ty) / (pb - pt); tFrac = (pr - tx) / (pr - pl) }
            val freq = exp(lnMin + fFrac * lnSpan)
            val age = (tFrac * timeLen / image.rowPx).toInt()
            val bin = (fFrac * image.bins).toInt().coerceIn(0, image.bins - 1)
            val v = image.valueAt(age, bin)
            val dbTxt = if (v < 0) "—" else Fmt.lufs(v * 120f / 255f - 120f) + " dB"
            val fTxt = if (freq >= 1000f) String.format(Locale.US, "%.2f kHz", freq / 1000f) else String.format(Locale.US, "%.0f Hz", freq)
            val tTxt = String.format(Locale.US, "−%.1f s", age * rowSec)
            c.drawLine(tx, pt, tx, pb, grid); c.drawLine(pl, ty, pr, ty, grid)
            tooltip.draw(c, tx, ty, "$fTxt · $tTxt · $dbTxt", width, height)
        }
    }

    private inline fun drawTimeTicks(c: Canvas, totalSec: Float, horizontal: Boolean = false, pos: (Float) -> Float) {
        val step = when { totalSec > 120f -> 30f; totalSec > 40f -> 10f; totalSec > 15f -> 5f; else -> 2f }
        var t = step
        while (t < totalSec) {
            val p = pos(t / totalSec)
            val label = "−${t.toInt()}s"
            if (!horizontal) {
                c.drawLine(pl, p, pr, p, timeGrid)   // 시간 눈금선
                c.drawText(label, width - 8f * d, p + tickText.textSize * 0.35f, tickText)
            } else {
                c.drawLine(p, pt, p, pb, timeGrid)
                c.drawText(label, p, height - 8f * d, tickCenter)
            }
            t += step
        }
    }

    // ───────── 3D ─────────
    private fun ensureMesh() {
        val (gx, gz) = when (Prefs.sgLod) { 0 -> 64 to 40; 2 -> 176 to 96; else -> 112 to 64 }
        if (gx == nx && gz == nz) return
        nx = gx; nz = gz
        verts = FloatArray(nx * nz * 2); colors = IntArray(nx * nz * 2); vals = FloatArray(nx * nz)
        indices = ShortArray((nx - 1) * (nz - 1) * 6); indexKey = -1
    }

    /** 뒤에서 앞으로 그리도록 사각형 순서를 정함 (방향이 바뀔 때만) */
    private fun buildIndices(zFarFirstOld: Boolean, xFarFirstHigh: Boolean) {
        val key = (if (zFarFirstOld) 1 else 0) + (if (xFarFirstHigh) 2 else 0) + nx * 4 + nz * 1000
        if (key == indexKey) return
        indexKey = key
        var p = 0
        for (jj in 0 until nz - 1) {
            val j = if (zFarFirstOld) nz - 2 - jj else jj
            for (ii in 0 until nx - 1) {
                val i = if (xFarFirstHigh) nx - 2 - ii else ii
                val a = (j * nx + i).toShort(); val b = (j * nx + i + 1).toShort()
                val cc = ((j + 1) * nx + i).toShort(); val dd = ((j + 1) * nx + i + 1).toShort()
                indices[p++] = a; indices[p++] = b; indices[p++] = cc
                indices[p++] = b; indices[p++] = dd; indices[p++] = cc
            }
        }
    }

    private fun draw3D(c: Canvas) {
        val pad = 8f * d
        image.configure(512, 1024)
        feed()
        // 카메라 버튼 — 큰 패널에서만
        val bh = if (isLarge) pillText.textSize + 10f * d else 0f
        val avail = width - pad * 2 - (pillText.measureText("3D") + 26f * d)
        val bw = (avail - 4f * d * 4) / 5f
        pillText.fitTextSize("Front Low", bw - 6f * d, 11f * d, 8f * d)
        for (i in 0 until 5) {
            if (!isLarge) { camPills[i].setEmpty(); continue }
            val x = pad + i * (bw + 4f * d)
            camPills[i].set(x, 6f * d, x + bw, 6f * d + bh)
            c.drawRoundRect(camPills[i], 6f * d, 6f * d, if (Prefs.sgCamera == i) pillOn else pillBg)
            c.drawText(CAMERAS[i], camPills[i].centerX(), camPills[i].centerY() + pillText.textSize * 0.35f, pillText)
        }
        pillText.textSize = 11f * d
        pl = pad; pt = if (isLarge) 6f * d + bh + 6f * d else pad; pr = width - pad; pb = height - pad
        if (pb - pt < 30f * d) return
        if (camKey != Prefs.sgCamera) {
            camKey = Prefs.sgCamera
            val (yw, pi) = CAM_ANGLES[Prefs.sgCamera.coerceIn(0, 4)]
            yaw = yw; pitch = pi
        }
        ensureMesh()
        if (image.bins == 0) return

        // 값 채우기: 히스토리 길이(초)만큼을 nz 줄로, 주파수는 nx 칸으로 (구간 최대값)
        val rowSec = max(1e-3f, image.rowSeconds)
        val histRows = (Prefs.sgHistory / rowSec).toInt().coerceIn(nz, max(nz, image.filled))
        val floor = floorDb()
        val bFloor = ((floor + 120f) / 120f * 255f)
        val bins = image.bins
        for (j in 0 until nz) {
            val a0 = j * histRows / nz
            val a1 = max(a0 + 1, (j + 1) * histRows / nz)
            val aStep = max(1, (a1 - a0) / 4)
            for (i in 0 until nx) {
                val b0 = i * bins / nx
                val b1 = max(b0 + 1, (i + 1) * bins / nx)
                var m = 0
                var age = a0
                while (age < a1) { var b = b0; while (b < b1) { val v = image.tiltedAt(age, b); if (v > m) m = v; b++ }; age += aStep }
                vals[j * nx + i] = ((m - bFloor) / (255f - bFloor)).coerceIn(0f, 1f)
            }
        }

        // 투영
        val cy = cos(yaw); val sy = sin(yaw); val cp = cos(pitch); val sp = sin(pitch)
        val hScale = Prefs.sgHeight * 2.4f
        val dist = 4f
        val f = min(pr - pl, (pb - pt) * 1.6f) * 0.42f * (Prefs.sgZoom / 2.4f) * zoomMul
        val cx = (pl + pr) / 2f; val cyS = pt + (pb - pt) * 0.58f
        for (j in 0 until nz) {
            val z = (j.toFloat() / (nz - 1) * 2f - 1f) * 0.8f      // j=0 최신(앞)
            val fog = 1f - 0.55f * j / (nz - 1)
            for (i in 0 until nx) {
                val u = i.toFloat() / (nx - 1) * 2f - 1f
                val k = j * nx + i
                val v = vals[k]
                val y = v * hScale
                val x1 = u * cy - z * sy
                val z1 = u * sy + z * cy
                val up = y * cp + z1 * sp
                val depth = z1 * cp - y * sp
                val s = f * dist / (dist + depth)
                verts[k * 2] = cx + x1 * s
                verts[k * 2 + 1] = cyS - up * s
                val base = image.lut[(bFloor + v * (255f - bFloor)).toInt().coerceIn(0, 255)]
                colors[k] = shade(base, fog * (0.75f + 0.25f * v))
            }
        }
        // 깊이 방향: z축이 멀어지는 쪽(cos(yaw)>0이면 오래된 줄이 뒤), x축은 sin(yaw)>0이면 높은 주파수가 뒤
        buildIndices(cy > 0f, sy > 0f)
        c.save()
        c.clipRect(pl, pt, pr, pb)
        c.drawVertices(Canvas.VertexMode.TRIANGLES, nx * nz * 2, verts, 0, null, 0, colors, 0, indices, 0, indices.size, meshPaint)
        // 앞쪽 가장자리 주파수 표시
        val sg = MeterModel.spectrogram
        val lnMin = ln(sg.fMin); val lnSpan = ln(sg.fMax) - lnMin
        val zFront = -0.8f
        for (fq in LABELS_3D) {
            if (fq > sg.fMax) break
            val u = (ln(fq) - lnMin) / lnSpan * 2f - 1f
            val x1 = u * cy - zFront * sy
            val z1 = u * sy + zFront * cy
            val s = f * dist / (dist + z1 * cp)
            c.drawText(Fmt.freq(fq), cx + x1 * s, cyS - z1 * sp * s + tickCenter.textSize * 1.3f, tickCenter)
        }
        c.restore()
    }

    private fun shade(color: Int, k: Float): Int {
        val r = ((color shr 16 and 0xFF) * k).toInt().coerceIn(0, 255)
        val g = ((color shr 8 and 0xFF) * k).toInt().coerceIn(0, 255)
        val b = ((color and 0xFF) * k).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    companion object {
        private val FREQS = floatArrayOf(50f, 100f, 200f, 500f, 1000f, 2000f, 5000f, 10000f)
        private val LABELS_3D = floatArrayOf(100f, 1000f, 10000f)
        val CAMERAS = arrayOf("Front High", "Front Low", "Diagonal", "Side Low", "Side High")
        /** yaw, pitch (라디안) */
        private val CAM_ANGLES = arrayOf(0f to 0.75f, 0f to 0.25f, 0.6f to 0.55f, 1.25f to 0.25f, 1.25f to 0.75f)
    }
}
