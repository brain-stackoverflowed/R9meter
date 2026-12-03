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

/** Targets 패널: 프리셋, Loudness/Peak 타깃, 허용오차, LRA 범위, 게이트 */
fun Activity.showTargetsDialog(server: MeterServer) {
    val st = MeterModel.state
    val presets = MeterModel.presets
    val col = column()

    lateinit var loud: Stepper
    lateinit var tol: Stepper
    lateinit var peak: Stepper
    lateinit var lraMin: Stepper
    lateinit var lraMax: Stepper
    lateinit var gateGroup: RadioGroup
    val gateIds = mapOf("off" to 1, "program" to 2, "dialogue" to 3)

    fun custom(key: String, v: Any) = server.sendState(JSONObject().put("preset", -1).put(key, v))

    val names = presets.map { "${it.name}  (${fmt(it.loudnessTarget)} ${it.unit})" } + "Custom"
    choice(col, "Loudness Standard Target Preset", names, if (st.preset in presets.indices) st.preset else presets.size) { pos ->
        val p = presets.getOrNull(pos) ?: return@choice
        // 프리셋 값 전체를 함께 보내서 화면도 즉시 갱신
        server.sendState(JSONObject().put("preset", pos).put("loudnessTarget", p.loudnessTarget.toDouble())
            .put("tolerance", p.tolerance.toDouble()).put("peakTarget", p.peakTarget.toDouble())
            .put("lraMin", p.lraMin.toDouble()).put("lraMax", p.lraMax.toDouble()).put("gate", p.gate))
        loud.update(p.loudnessTarget); tol.update(p.tolerance); peak.update(p.peakTarget)
        lraMin.update(p.lraMin); lraMax.update(p.lraMax)
        gateGroup.check(gateIds[p.gate] ?: 2)
    }

    loud = Stepper(this, col, "Loudness Target", MeterModel.unit, st.loudnessTarget, 0.1f, 1f, -70f, 0f) { custom("loudnessTarget", it.toDouble()) }
    tol = Stepper(this, col, "Tolerance (±)", "LU", st.tolerance, 0.5f, 1f, 0f, 10f) { custom("tolerance", it.toDouble()) }
    peak = Stepper(this, col, "Peak Target", "dBTP", st.peakTarget, 0.1f, 1f, -20f, 3f) { custom("peakTarget", it.toDouble()) }
    lraMin = Stepper(this, col, "LRA Target — 최소", "LU", st.lraMin, 1f, 5f, 0f, 30f) { custom("lraMin", it.toDouble()) }
    lraMax = Stepper(this, col, "LRA Target — 최대", "LU", st.lraMax, 1f, 5f, 0f, 30f) { custom("lraMax", it.toDouble()) }

    col.addView(sectionLabel("Gate (Integrated 계산 방식)"))
    gateGroup = RadioGroup(this)
    listOf(1 to "Off — BS.1770-1 (게이트 없음)", 2 to "Program — BS.1770-2/3/4 (-10 LU 상대 게이트)",
        3 to "Dialogue — 3차 구현 예정 (지금은 Program으로 계산)").forEach { (id, label) ->
        gateGroup.addView(RadioButton(this).apply { this.id = id; text = label; setTextColor(Col.TEXT) })
    }
    gateGroup.check(gateIds[st.gate] ?: 2)
    gateGroup.setOnCheckedChangeListener { _, id ->
        val g = gateIds.entries.firstOrNull { it.value == id }?.key ?: return@setOnCheckedChangeListener
        if (g != MeterModel.state.gate) custom("gate", g)
    }
    col.addView(gateGroup)

    AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle("Targets")
        .setView(ScrollView(this).apply { addView(col) })
        .setPositiveButton("닫기", null)
        .show()
}

private fun fmt(v: Float) = String.format(Locale.US, "%.0f", v)

fun Activity.showLoudnessOptions(server: MeterServer) {
    val col = column()
    choice(col, "Range", listOf("dB (linear)", "dB (non-linear)", "BS1771", "EBU +9", "EBU +18"), Prefs.loudRange) { Prefs.loudRange = it }
    choice(col, "Scale", listOf("Absolute (LUFS)", "Relative (LU, 타깃 기준)"), Prefs.loudScale) { Prefs.loudScale = it }
    col.addView(sectionLabel("측정"))
    check(col, "트랜스포트 정지 중에도 측정 (DAW 밖 호스트용)", MeterModel.state.measureWhenStopped) {
        server.sendState(JSONObject().put("measureWhenStopped", it))
    }
    AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle("Loudness 옵션").setView(col).setPositiveButton("닫기", null).show()
}

fun Activity.showHistoryOptions() {
    val col = column()
    check(col, "Integrated 트레이스", Prefs.showI) { Prefs.showI = it }
    check(col, "Short-term 트레이스", Prefs.showS) { Prefs.showS = it }
    check(col, "Momentary 트레이스", Prefs.showM) { Prefs.showM = it }
    col.addView(sectionLabel("핀치: 시간축 확대 · 길게 누르기: 수치 보기 · 더블탭: 확대 초기화\nCSV 내보내기는 PC 플러그인 창에서"))
    AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle("History 옵션").setView(col).setPositiveButton("닫기", null).show()
}

fun Activity.showLevelsOptions(server: MeterServer) {
    val col = column()
    choice(col, "Meter Display Type", listOf("Peak + RMS", "K-System"), Prefs.levelType) { Prefs.levelType = it }
    choice(col, "Scale (Peak + RMS)", listOf("dB (linear)", "dB (non-linear)"), Prefs.levelScale) { Prefs.levelScale = it }
    choice(col, "Scale (K-System)", listOf("K-12", "K-14", "K-20"), Prefs.kScale) { Prefs.kScale = it }
    check(col, "Show Peak Hold", Prefs.showPeakHold) { Prefs.showPeakHold = it }
    choice(col, "Peak Hold Time", Prefs.peakHoldNames.toList(), Prefs.peakHoldIdx) { Prefs.peakHoldIdx = it }
    val rmsOptions = listOf(50f, 100f, 300f, 600f, 1000f, 3000f)
    val curRms = rmsOptions.indexOfFirst { kotlin.math.abs(it - MeterModel.state.rmsIntegrationMs) < 1f }.let { if (it < 0) 2 else it }
    choice(col, "RMS Integration Time", rmsOptions.map { "${it.toInt()} ms" }, curRms) {
        server.sendState(JSONObject().put("rmsIntegrationMs", rmsOptions[it].toDouble()))
    }
    choice(col, "Readout Type", listOf("Peak Hold", "Peak", "RMS"), Prefs.readout) { Prefs.readout = it }
    choice(col, "Color", listOf("Green", "Blue", "Mono"), Prefs.levelColor) { Prefs.levelColor = it }
    col.addView(sectionLabel("더블탭: 피크홀드 · 클립 표시 리셋"))
    AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle("Levels 옵션").setView(ScrollView(this).apply { addView(col) }).setPositiveButton("닫기", null).show()
}

// ---------------------------------------------------------------- 새 미터 옵션
private val avgOptions = listOf(0f to "Real-time", 100f to "100 ms", 300f to "300 ms", 1000f to "1 s", 3000f to "3 s", -1f to "Infinite")
private val fftOptions = listOf(1024, 2048, 4096, 8192, 16384, 32768)
private val windowNames = listOf("Hann", "Hamming", "Blackman", "Blackman-Harris", "Flat Top", "Rectangular")
private val overlapOptions = listOf(0.5f to "50 %", 0.75f to "75 %", 0.875f to "87.5 %")

private fun Activity.fftChoices(col: LinearLayout, server: MeterServer) {
    val st = MeterModel.state
    choice(col, "Window Size", fftOptions.map { it.toString() }, fftOptions.indexOf(st.fftSize).let { if (it < 0) 3 else it }) {
        server.sendState(JSONObject().put("fftSize", fftOptions[it]))
    }
    choice(col, "Window", windowNames, st.windowType) { server.sendState(JSONObject().put("windowType", it)) }
    choice(col, "Overlap", overlapOptions.map { it.second }, overlapOptions.indexOfFirst { kotlin.math.abs(it.first - st.overlap) < 0.01f }.let { if (it < 0) 1 else it }) {
        server.sendState(JSONObject().put("overlap", overlapOptions[it].first.toDouble()))
    }
}

fun Activity.showSpectrumOptions(server: MeterServer) {
    val col = column()
    val st = MeterModel.state
    choice(col, "Spectrum Type", listOf("Linear", "1/3 Octave", "Full Octave", "Critical Bands"), st.spectrumType) {
        server.sendState(JSONObject().put("spectrumType", it))
    }
    choice(col, "Average Time", avgOptions.map { it.second }, avgOptions.indexOfFirst { kotlin.math.abs(it.first - st.spectrumAvgMs) < 1f }.let { if (it < 0) 2 else it }) {
        server.sendState(JSONObject().put("spectrumAvgMs", avgOptions[it].first.toDouble()))
    }
    check(col, "Show Peak Hold", Prefs.specShowPeak) { Prefs.specShowPeak = it }
    choice(col, "Peak Hold Time", Prefs.peakHoldNames.toList(), Prefs.specPeakIdx) { Prefs.specPeakIdx = it }
    fftChoices(col, server)
    choice(col, "표시 범위", listOf("60 dB", "90 dB", "120 dB"), Prefs.specRange) { Prefs.specRange = it }
    AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle("Spectrum 옵션").setView(ScrollView(this).apply { addView(col) }).setPositiveButton("닫기", null).show()
}

fun Activity.showSpectrogramOptions(server: MeterServer) {
    val col = column()
    choice(col, "Perspective", listOf("2D", "3D (경량 워터폴)"), Prefs.sgMode) { Prefs.sgMode = it }
    choice(col, "Color", listOf("Hot", "Ice", "Gray"), Prefs.sgColor) { Prefs.sgColor = it }
    choice(col, "Scroll Speed (2D)", listOf("빠름", "보통", "느림"), Prefs.sgSpeed) { Prefs.sgSpeed = it }
    choice(col, "3D 카메라", listOf("Front", "Diagonal", "Side"), Prefs.sgCamera) { Prefs.sgCamera = it }
    choice(col, "바닥 레벨", listOf("−80 dB", "−100 dB", "−120 dB"), Prefs.sgFloor) { Prefs.sgFloor = it }
    col.addView(sectionLabel("FFT (Spectrum과 공유)"))
    fftChoices(col, server)
    AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle("Spectrogram 옵션").setView(ScrollView(this).apply { addView(col) }).setPositiveButton("닫기", null).show()
}

fun Activity.showSoundFieldOptions(server: MeterServer) {
    val col = column()
    choice(col, "Vectorscope Mode", listOf("Polar Sample", "Polar Level", "Lissajous"), Prefs.sfMode) { Prefs.sfMode = it }
    choice(col, "Polar Level Detection", listOf("Peak", "RMS", "Envelope"), MeterModel.state.polarDetection) {
        server.sendState(JSONObject().put("polarDetection", it))
    }
    col.addView(sectionLabel("미터를 탭하면 잔상이 지워집니다. 클립된 샘플은 빨간 점."))
    AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle("Sound Field 옵션").setView(col).setPositiveButton("닫기", null).show()
}


/** 앱 설정 (헤더 ⚙): 성능 */
fun Activity.showAppSettings(onChanged: () -> Unit) {
    val col = column()
    col.addView(sectionLabel("성능 — R9은 발열이 쌓이면 느려지거나 멈춥니다"))
    check(col, "60fps로 그리기 (기본 30fps, 켜면 발열 증가)", Prefs.fps60) { Prefs.fps60 = it; onChanged() }
    check(col, "저지연 WiFi (끊김이 있을 때만 켜세요, 전력 사용 증가)", Prefs.lowLatencyWifi) { Prefs.lowLatencyWifi = it; onChanged() }
    col.addView(sectionLabel("패널이 많을수록 무거워집니다. 자주 보는 패널만 레이아웃에 두는 것을 권장합니다."))
    AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle("앱 설정").setView(col).setPositiveButton("닫기", null).show()
}
