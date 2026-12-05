package com.r9meter.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import com.r9meter.model.MeterModel
import com.r9meter.net.MeterServer
import org.json.JSONObject
import java.util.Locale

private fun Activity.dp(v: Float) = (v * resources.displayMetrics.density).toInt()

fun Activity.makeButton(text: String, onClick: () -> Unit) = TextView(this).apply {
    this.text = text
    setTextColor(Col.TEXT)
    textSize = 15f
    isSingleLine = true
    ellipsize = android.text.TextUtils.TruncateAt.END
    gravity = Gravity.CENTER
    setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
    background = GradientDrawable().apply { cornerRadius = dp(8f).toFloat(); setColor(Col.BUTTON) }
    setOnClickListener { onClick() }
}

private fun Activity.column(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(20f), dp(12f), dp(20f), dp(12f))
}

private fun Activity.sectionLabel(text: String) = TextView(this).apply {
    this.text = text
    setTextColor(Col.DIM)
    textSize = 13f
    setPadding(0, dp(14f), 0, dp(4f))
}

private fun Activity.choice(parent: LinearLayout, label: String, options: List<String>, current: Int, onSelect: (Int) -> Unit) {
    parent.addView(sectionLabel(label))
    val sp = Spinner(this)
    sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, options)
    sp.setSelection(current.coerceIn(0, options.size - 1))
    sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        var first = true
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
            if (first) { first = false; return }
            onSelect(pos)
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }
    parent.addView(sp)
}

private fun Activity.check(parent: LinearLayout, label: String, current: Boolean, onChange: (Boolean) -> Unit) {
    parent.addView(CheckBox(this).apply {
        text = label
        isChecked = current
        setTextColor(Col.TEXT)
        setOnCheckedChangeListener { _, b -> onChange(b) }
    })
}

/** 값 스테퍼: [−big][−small] 값 [+small][+big] */
private class Stepper(
    val act: Activity, parent: LinearLayout, label: String, val unit: String,
    var value: Float, val small: Float, val big: Float, val lo: Float, val hi: Float,
    val onChange: (Float) -> Unit,
) {
    private val valueView = TextView(act)

    init {
        parent.addView(act.sectionLabel(label))
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun btn(t: String, delta: Float) = act.makeButton(t) { set(value + delta) }.apply {
            maxLines = 1; textSize = 13f; setPadding(0, paddingTop, 0, paddingBottom) // 버튼 글자가 두 줄로 깨지지 않게
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(4, 0, 4, 0) }
        }
        row.addView(btn(fmtDelta(-big), -big))
        row.addView(btn(fmtDelta(-small), -small))
        valueView.apply {
            setTextColor(Col.TEXT); textSize = 17f; gravity = Gravity.CENTER; maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.9f)
        }
        row.addView(valueView)
        row.addView(btn(fmtDelta(small), small))
        row.addView(btn(fmtDelta(big), big))
        parent.addView(row)
        refresh()
    }

    private fun fmtDelta(v: Float) = (if (kotlin.math.abs(v) < 1f) String.format(Locale.US, "%+.1f", v).replace("0.", ".") else String.format(Locale.US, "%+.0f", v)).replace('-', '−')

    fun set(v: Float) {
        value = (Math.round(v.coerceIn(lo, hi) * 10f) / 10f)
        refresh()
        onChange(value)
    }

    fun update(v: Float) { value = v; refresh() }
    private fun refresh() { valueView.text = String.format(Locale.US, "%.1f %s", value, unit) }
}

/** LRA 범위용 두 손잡이 바 (0..30 LU) */
@android.annotation.SuppressLint("ViewConstructor")
private class RangeBar(ctx: Activity, var lo: Float, var hi: Float, val max: Float, val onChange: (Float, Float) -> Unit) : View(ctx) {
    private val dd = resources.displayMetrics.density
    private val track = Paints.fill(Col.TROUGH)
    private val sel = Paints.fill(0xFF8E9196.toInt())
    private val knob = Paints.fill(Col.TEXT)
    private val txt = Paints.text(Col.TEXT, 13f * dd, Paints.bold, android.graphics.Paint.Align.CENTER)
    private val tick = Paints.text(Col.DIM, 10.5f * dd, align = android.graphics.Paint.Align.CENTER)
    private var active = -1
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (64 * dd).toInt())
    private fun xOf(v: Float) = 14 * dd + v / max * (width - 28 * dd)
    private fun vOf(x: Float) = (Math.round((x - 14 * dd) / (width - 28 * dd) * max)).toFloat().coerceIn(0f, max)
    override fun onDraw(c: android.graphics.Canvas) {
        val cy = 34 * dd
        c.drawRoundRect(xOf(0f), cy - 3 * dd, xOf(max), cy + 3 * dd, 3 * dd, 3 * dd, track)
        c.drawRect(xOf(lo), cy - 3 * dd, xOf(hi), cy + 3 * dd, sel)
        c.drawCircle(xOf(lo), cy, 9 * dd, knob); c.drawCircle(xOf(hi), cy, 9 * dd, knob)
        c.drawText("${lo.toInt()}", xOf(lo), cy - 14 * dd, txt); c.drawText("${hi.toInt()}", xOf(hi), cy - 14 * dd, txt)
        var t = 0f; while (t <= max) { c.drawText("${t.toInt()}", xOf(t), cy + 24 * dd, tick); t += 5f }
    }
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        val v = vOf(e.x)
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                active = if (kotlin.math.abs(v - lo) <= kotlin.math.abs(v - hi) && !(lo == hi && v > hi)) 0 else 1
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                if (active >= 0) onChange(lo, hi); active = -1; return true
            }
        }
        if (active == 0) lo = minOf(v, hi) else if (active == 1) hi = maxOf(v, lo)
        invalidate()
        return true
    }
    fun set(a: Float, b: Float) { lo = a; hi = b; invalidate() }
}

/** Targets 팝업 (Insight 2와 같은 구성): 프리셋 · Peak · Loudness(± 허용오차) · LRA 범위 · Gate */
fun Activity.showTargetsDialog(server: MeterServer) {
    val st = MeterModel.state
    val presets = MeterModel.presets
    val col = column()

    lateinit var loud: Stepper
    lateinit var tol: Stepper
    lateinit var peak: Stepper
    lateinit var lra: RangeBar
    lateinit var gateGroup: RadioGroup
    val gateIds = mapOf("off" to 1, "dialogue" to 2, "program" to 3)

    fun custom(o: JSONObject) = server.sendState(o.put("preset", -1))

    val names = presets.map { "${it.name}  (${fmt(it.loudnessTarget)} ${it.unit})" } + "Custom"
    choice(col, "Preset", names, if (st.preset in presets.indices) st.preset else presets.size) { pos ->
        val p = presets.getOrNull(pos) ?: return@choice
        server.sendState(JSONObject().put("preset", pos).put("loudnessTarget", p.loudnessTarget.toDouble())
            .put("tolerance", p.tolerance.toDouble()).put("peakTarget", p.peakTarget.toDouble())
            .put("lraMin", p.lraMin.toDouble()).put("lraMax", p.lraMax.toDouble()).put("gate", p.gate))
        loud.update(p.loudnessTarget); tol.update(p.tolerance); peak.update(p.peakTarget)
        lra.set(p.lraMin, p.lraMax)
        gateGroup.check(gateIds[p.gate] ?: 3)
    }

    peak = Stepper(this, col, "Peak", "dBTP", st.peakTarget, 0.1f, 1f, -20f, 3f) { custom(JSONObject().put("peakTarget", it.toDouble())) }
    loud = Stepper(this, col, "Loudness", MeterModel.unit, st.loudnessTarget, 0.1f, 1f, -70f, 0f) { custom(JSONObject().put("loudnessTarget", it.toDouble())) }
    tol = Stepper(this, col, "Tolerance (±)", "LU", st.tolerance, 0.5f, 1f, 0f, 10f) { custom(JSONObject().put("tolerance", it.toDouble())) }

    col.addView(sectionLabel("Loudness Range (LU)"))
    lra = RangeBar(this, st.lraMin, st.lraMax, 30f) { a, b -> custom(JSONObject().put("lraMin", a.toDouble()).put("lraMax", b.toDouble())) }
    col.addView(lra)

    col.addView(sectionLabel("Gate"))
    gateGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
    listOf(1 to "Off", 2 to "Dialogue", 3 to "Program").forEach { (id, label) ->
        gateGroup.addView(RadioButton(this).apply { this.id = id; text = label; setTextColor(Col.TEXT) },
            RadioGroup.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }
    gateGroup.check(gateIds[st.gate] ?: 3)
    gateGroup.setOnCheckedChangeListener { _, id ->
        val g = gateIds.entries.firstOrNull { it.value == id }?.key ?: return@setOnCheckedChangeListener
        if (g != MeterModel.state.gate) custom(JSONObject().put("gate", g))
    }
    col.addView(gateGroup)

    AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle("Targets")
        .setView(ScrollView(this).apply { addView(col) })
        .setPositiveButton("닫기", null)
        .show()
}

private fun fmt(v: Float) = String.format(Locale.US, "%.0f", v)

private fun Activity.dialog(title: String, col: LinearLayout) {
    AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle(title).setView(ScrollView(this).apply { addView(col) }).setPositiveButton("닫기", null).show()
}

/** Insight: Loudness — Range / Scale / Measure when stopped */
fun Activity.showLoudnessOptions(server: MeterServer) {
    val col = column()
    choice(col, "Range", DbScale.names, Prefs.loudRange) { Prefs.loudRange = it }
    choice(col, "Scale", listOf("Absolute (LUFS)", "Relative (LU)"), Prefs.loudScale) { Prefs.loudScale = it }
    check(col, "정지 중에도 계속 측정 (잔향까지)", MeterModel.state.measureWhenStopped) {
        server.sendState(JSONObject().put("measureStopped", it))
    }
    col.addView(sectionLabel("I 막대 왼쪽: 세로 괄호 = LRA 범위 (낮은 쪽~높은 쪽 Short-term 분포)\n점선 = Loudness 타깃 · 초록 = 타깃 이하, 노랑/빨강 = 초과\n패널이 낮으면 자동으로 축소 보기 (막대 대신 수치)"))
    dialog("Loudness", col)
}

/** Insight: History — Show I / S / M */
fun Activity.showHistoryOptions() {
    val col = column()
    check(col, "Integrated", Prefs.showI) { Prefs.showI = it }
    check(col, "Short-term", Prefs.showS) { Prefs.showS = it }
    check(col, "Momentary", Prefs.showM) { Prefs.showM = it }
    col.addView(sectionLabel("핀치: 시간축 확대 · 길게 누르기: 그 시점 수치 · 더블탭: 확대 초기화\nCSV 내보내기는 PC 플러그인 창에서"))
    dialog("History", col)
}

/** Insight: Levels — Meter display type / Scale / Peak hold / Integration / Readout / Color */
fun Activity.showLevelsOptions(server: MeterServer) {
    val col = column()
    choice(col, "Meter Display Type", listOf("Peak + RMS", "K-System"), Prefs.levelType) { Prefs.levelType = it }
    choice(col, "Scale", DbScale.names, Prefs.levelScale) { Prefs.levelScale = it }
    choice(col, "K-System Type", listOf("K-12", "K-14", "K-20"), Prefs.kScale) { Prefs.kScale = it }
    check(col, "Show Peak Hold", Prefs.showPeakHold) { Prefs.showPeakHold = it }
    choice(col, "Peak Hold Time (ms)", Prefs.peakHoldNames.toList(), Prefs.peakHoldIdx) { Prefs.peakHoldIdx = it }
    val rmsOptions = listOf(50f, 100f, 300f, 600f, 1000f, 3000f)
    val curRms = rmsOptions.indexOfFirst { kotlin.math.abs(it - MeterModel.state.rmsIntegrationMs) < 1f }.let { if (it < 0) 2 else it }
    choice(col, "RMS Integration Time", rmsOptions.map { "${it.toInt()} ms" }, curRms) {
        server.sendState(JSONObject().put("rmsIntegrationMs", rmsOptions[it].toDouble()))
    }
    choice(col, "Readout", listOf("Max Peak", "Peak Hold", "Peak"), Prefs.readout) { Prefs.readout = it }
    choice(col, "Color", listOf("Grayscale", "Green", "Blue"), Prefs.levelColor) { Prefs.levelColor = it }
    col.addView(sectionLabel("더블탭: 피크홀드 · Max Peak · 클립 리셋"))
    dialog("Levels", col)
}

// ---------------------------------------------------------------- Spectrum / Spectrogram / Sound Field
private val avgOptions = listOf(0f to "Real-time", 100f to "100 ms", 300f to "300 ms", 1000f to "1 s", 3000f to "3 s", -1f to "Infinite")
private val fftOptions = listOf(1024, 2048, 4096, 8192, 16384)
private val fftOptionsSpec = listOf(1024, 2048, 4096, 8192, 16384, 32768)
private val windowNames = listOf("Hann", "Hamming", "Blackman", "Bartlett", "Kaiser")
private val overlapOptions = listOf(0.5f to "2x (50 %)", 0.75f to "4x (75 %)", 0.875f to "8x (87.5 %)")

private fun Activity.fftChoices(col: LinearLayout, server: MeterServer, sizeKey: String, overlapKey: String, size: Int, overlap: Float) {
    val opts = if (sizeKey == "fftSize") fftOptionsSpec else fftOptions
    choice(col, "FFT Size (클수록 저역 해상도↑, 반응↓)", opts.map { "$it  (${String.format(Locale.US, "%.1f", 48000.0 / it)} Hz 간격)" }, opts.indexOf(size).let { if (it < 0) 3 else it }) {
        server.sendState(JSONObject().put(sizeKey, opts[it]))
    }
    choice(col, "Overlap", overlapOptions.map { it.second }, overlapOptions.indexOfFirst { kotlin.math.abs(it.first - overlap) < 0.01f }.let { if (it < 0) 0 else it }) {
        server.sendState(JSONObject().put(overlapKey, overlapOptions[it].first.toDouble()))
    }
}

fun Activity.showSpectrumOptions(server: MeterServer) {
    val col = column()
    val st = MeterModel.state
    choice(col, "Spectrum Type", listOf("Linear", "1/3 Octave", "Full Octave", "Critical Bands"), st.spectrumType) {
        server.sendState(JSONObject().put("spectrumType", it))
    }
    choice(col, "Average Time", avgOptions.map { it.second }, avgOptions.indexOfFirst { kotlin.math.abs(it.first - st.spectrumAvgMs) < 1f }.let { if (it < 0) 0 else it }) {
        server.sendState(JSONObject().put("spectrumAvgMs", avgOptions[it].first.toDouble()))
    }
    check(col, "Show Peak Hold", Prefs.specShowPeak) { Prefs.specShowPeak = it }
    choice(col, "Peak Hold Time (ms)", Prefs.peakHoldNames.toList(), Prefs.specPeakIdx) { Prefs.specPeakIdx = it }
    fftChoices(col, server, "fftSize", "overlap", st.fftSize, st.overlap)
    val pts = listOf(256, 512, 1024, 2048)
    choice(col, "Resolution (표시 점 수, 클수록 R9 부담↑)", pts.map { "$it" }, pts.indexOf(st.specPoints).let { if (it < 0) 1 else it }) {
        server.sendState(JSONObject().put("specPoints", pts[it]))
    }
    choice(col, "Window", windowNames, st.windowType) { server.sendState(JSONObject().put("windowType", it)) }
    col.addView(sectionLabel("표시"))
    choice(col, "dB Range (오른쪽 위 버튼과 같음)", listOf("60 dB", "90 dB", "120 dB"), Prefs.specRange) { Prefs.specRange = it }
    choice(col, "Smoothing", listOf("없음", "1/12 oct", "1/6 oct", "1/3 oct"), Prefs.specSmooth) { Prefs.specSmooth = it }
    choice(col, "Tilt (1 kHz 기준, Pro-Q 기본 4.5)", listOf("0 dB/oct", "3 dB/oct", "4.5 dB/oct", "6 dB/oct"), Prefs.specTiltDisp) { Prefs.specTiltDisp = it }
    choice(col, "Style", listOf("테마 따라", "선 + 그라데이션", "컬러맵 채움", "Color Bars (레벨별 색)"), Prefs.specStyle + 1) { Prefs.specStyle = it - 1 }
    col.addView(sectionLabel("레조넌스 (빨간 띠)\n장기 평균이 주변 1옥타브 평균보다 임계값 이상 튀어나온 좁은 피크를 표시합니다."))
    choice(col, "감도", listOf("끔", "약하게 (+8 dB)", "보통 (+6 dB)", "강하게 (+4 dB)"), Prefs.resLevel) { Prefs.resLevel = it }
    choice(col, "평균 시간", listOf("0.5 s", "1 s", "3 s"), Prefs.resSec) { Prefs.resSec = it }
    check(col, "기준선 표시 (평균 곡선 + 빨간 점선 = 임계선)", Prefs.resRef) { Prefs.resRef = it }
    check(col, "워터폴 히스토리 (패널이 충분히 높을 때)", Prefs.specWaterfall) { Prefs.specWaterfall = it }
    dialog("Spectrum", col)
}

fun Activity.showSpectrogramOptions(server: MeterServer) {
    val col = column()
    val st = MeterModel.state
    choice(col, "Perspective", listOf("2D", "3D"), Prefs.sgMode) { Prefs.sgMode = it }
    choice(col, "Color", SgPalette.names, Prefs.sgColor) { Prefs.sgColor = it }
    choice(col, "Scroll Speed", listOf("Max Info", "Fast", "Medium", "Slow"), Prefs.sgSpeed) { Prefs.sgSpeed = it }
    choice(col, "2D 방향", listOf("주파수 가로 · 시간 ↓", "주파수 세로 · 시간 →"), Prefs.sgOrient) { Prefs.sgOrient = it }
    choice(col, "Floor", listOf("−80 dB", "−100 dB", "−120 dB"), Prefs.sgFloor) { Prefs.sgFloor = it }
    choice(col, "Top (가장 밝은 레벨)", listOf("0 dB", "−12 dB", "−24 dB", "−36 dB"), Prefs.sgTop) { Prefs.sgTop = it }
    choice(col, "Tilt (고역이 묻히지 않게, 색에만 적용)", listOf("끔", "3 dB/oct", "4.5 dB/oct", "6 dB/oct"), Prefs.sgTilt) { Prefs.sgTilt = it }
    col.addView(sectionLabel("3D"))
    choice(col, "Camera", SpectrogramView.CAMERAS.toList(), Prefs.sgCamera) { Prefs.sgCamera = it }
    val zooms = listOf(1.6f, 2f, 2.4f, 3f, 3.6f)
    choice(col, "Zoom", zooms.map { String.format(Locale.US, "%.1f", it) }, zooms.indexOfFirst { kotlin.math.abs(it - Prefs.sgZoom) < 0.05f }.let { if (it < 0) 2 else it }) { Prefs.sgZoom = zooms[it] }
    val heights = listOf(0.2f, 0.333f, 0.5f, 0.7f)
    choice(col, "Height", listOf("Low", "Medium", "High", "Max"), heights.indexOfFirst { kotlin.math.abs(it - Prefs.sgHeight) < 0.01f }.let { if (it < 0) 1 else it }) { Prefs.sgHeight = heights[it] }
    val hist = listOf(4f, 8f, 12f, 16f)
    choice(col, "History Length", hist.map { "${it.toInt()} s" }, hist.indexOfFirst { kotlin.math.abs(it - Prefs.sgHistory) < 0.1f }.let { if (it < 0) 1 else it }) { Prefs.sgHistory = hist[it] }
    choice(col, "Level of Detail", listOf("Low", "Medium", "High (무거움)"), Prefs.sgLod) { Prefs.sgLod = it }
    col.addView(sectionLabel("FFT (Spectrogram 전용)"))
    fftChoices(col, server, "sgFftSize", "sgOverlap", st.sgFftSize, st.sgOverlap)
    val bins = listOf(256, 512, 1024)
    choice(col, "Resolution (주파수 빈 수, 클수록 R9 부담↑)", bins.map { "$it" }, bins.indexOf(st.sgBins).let { if (it < 0) 1 else it }) {
        server.sendState(JSONObject().put("sgBins", bins[it]))
    }
    col.addView(sectionLabel("2D: 손가락을 대면 주파수·시간·dB 표시 · 3D: 드래그 회전, 핀치 확대"))
    dialog("Spectrogram", col)
}

fun Activity.showSoundFieldOptions(server: MeterServer) {
    val col = column()
    choice(col, "Vectorscope Mode", listOf("Polar Sample", "Polar Level", "Lissajous"), Prefs.sfMode) { Prefs.sfMode = it }
    choice(col, "Polar Level Detection", listOf("Peak", "RMS", "Envelope"), MeterModel.state.polarDetection) {
        server.sendState(JSONObject().put("polarDetection", it))
    }
    choice(col, "Color Mode", listOf("Static", "RGB (주파수 균형: 저역 빨강 · 중역 초록 · 고역 파랑)", "Multi-Band (저/중/고역 겹쳐 그리기)"), Prefs.sfColor) { Prefs.sfColor = it }
    choice(col, "Correlation Meter", listOf("Single-Band", "Multi-Band (저/중/고역 따로)"), Prefs.sfCorr) { Prefs.sfCorr = it }
    col.addView(sectionLabel("미터를 탭하면 잔상이 지워집니다. 클립된 샘플은 빨간 점.\n대역 경계: 200 Hz / 3 kHz"))
    dialog("Sound Field", col)
}

fun Activity.showVuOptions() {
    val col = column()
    choice(col, "Channels", listOf("L + R", "M + S", "L", "R", "Mid", "Side"), Prefs.vuChannels) { Prefs.vuChannels = it }
    choice(col, "Style", listOf("Style 1 (어두운 판)", "Style 2 (밝은 판)"), Prefs.vuStyle) { Prefs.vuStyle = it }
    val cals = listOf(-24, -22, -20, -18, -16, -14, -12, -10, -8)
    choice(col, "Cal (0 VU = dBFS RMS)", cals.map { "${Fmt.neg(it)} dBFS" }, cals.indexOf(Prefs.vuCal).let { if (it < 0) 3 else it }) { Prefs.vuCal = cals[it] }
    val pk = listOf(-12, -9, -6, -3, -1)
    choice(col, "Peak 램프 (샘플 피크 기준)", pk.map { "${Fmt.neg(it)} dBFS" }, pk.indexOf(Prefs.vuPeakDb).let { if (it < 0) 2 else it }) { Prefs.vuPeakDb = pk[it] }
    col.addView(sectionLabel("바늘: 표준 VU 응답 (300 ms에 99 %) · Clip 램프: 0 dBFS"))
    dialog("VU", col)
}

fun Activity.showWaveformOptions() {
    val col = column()
    choice(col, "Channels", listOf("L / R (두 줄)", "M / S (두 줄)", "L", "R", "Mid", "Side"), Prefs.wfChannels) { Prefs.wfChannels = it }
    choice(col, "Color Mode", listOf("Static", "Multi-Band (저역 빨강 · 중역 초록 · 고역 파랑)", "Color Map (주파수 → 테마 컬러맵)"), Prefs.wfColor) { Prefs.wfColor = it }
    choice(col, "Speed", listOf("Fast (약 3초)", "Medium (약 6초)", "Slow (약 13초)", "Very Slow (약 26초)"), Prefs.wfSpeed) { Prefs.wfSpeed = it }
    check(col, "Loop (스크롤 대신 고정 화면에 덮어쓰기)", Prefs.wfLoop) { Prefs.wfLoop = it }
    dialog("Waveform", col)
}

fun Activity.showOscilloscopeOptions(server: MeterServer) {
    val col = column()
    check(col, "Follow Pitch (주기를 추적해 파형을 멈춰 보이게)", MeterModel.state.scopeFollow) {
        server.sendState(JSONObject().put("scopeFollow", it))
    }
    choice(col, "Cycle", listOf("Multi (약 85 ms)", "Single (2주기)"), Prefs.oscCycle) { Prefs.oscCycle = it }
    check(col, "Auto Gain", Prefs.oscAutoGain) { Prefs.oscAutoGain = it }
    dialog("Oscilloscope", col)
}

/** 앱 설정 (헤더 ⚙): 성능 */
fun Activity.showAppSettings(onChanged: () -> Unit, onTheme: (String) -> Unit) {
    val col = column()
    val names = Themes.names()
    lateinit var dlg: AlertDialog
    choice(col, "테마 (PC 플러그인의 \"테마\" 탭에서 새로 만들 수 있음)", names, names.indexOf(Themes.currentName).coerceAtLeast(0)) {
        dlg.dismiss(); onTheme(names[it])
    }
    col.addView(sectionLabel("연결"))
    val portRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    portRow.addView(TextView(this).apply { text = "연결 포트"; textSize = 15f; setTextColor(Col.TEXT); isSingleLine = true },
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    val portEdit = android.widget.EditText(this).apply {
        setText(Prefs.listenPort.toString()); textSize = 15f; setTextColor(Col.TEXT); isSingleLine = true
        inputType = android.text.InputType.TYPE_CLASS_NUMBER
        filters = arrayOf(android.text.InputFilter.LengthFilter(5))
        setOnEditorActionListener { v, _, _ ->
            val p = v.text.toString().toIntOrNull()
            if (p != null && p in 1024..65535) { Prefs.listenPort = p; onChanged() } else setText(Prefs.listenPort.toString())
            false
        }
    }
    portRow.addView(portEdit, LinearLayout.LayoutParams((90 * resources.displayMetrics.density).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
    col.addView(portRow)
    col.addView(sectionLabel("PC 플러그인의 포트와 같아야 합니다 (기본 7777). ADB 포트 5555와는 별개입니다."))
    col.addView(sectionLabel("성능 — R9은 발열이 쌓이면 느려지거나 멈춥니다"))
    check(col, "60fps로 그리기 (기본 30fps, 켜면 발열 증가)", Prefs.fps60) { Prefs.fps60 = it; onChanged() }
    check(col, "저지연 WiFi (끊김이 있을 때만 켜세요, 전력 사용 증가)", Prefs.lowLatencyWifi) { Prefs.lowLatencyWifi = it; onChanged() }
    col.addView(sectionLabel("패널 조합은 위쪽 레이아웃 이름을 누르면 바꿀 수 있습니다."))
    dlg = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle("앱 설정").setView(ScrollView(this).apply { addView(col) }).setPositiveButton("닫기", null)
        .setOnDismissListener {   // 완료 키 없이 닫아도 포트 반영
            val p = portEdit.text.toString().toIntOrNull()
            if (p != null && p in 1024..65535 && p != Prefs.listenPort) { Prefs.listenPort = p; onChanged() }
        }
        .show()
}
