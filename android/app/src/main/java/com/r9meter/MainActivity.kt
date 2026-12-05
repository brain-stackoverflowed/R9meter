package com.r9meter

import android.app.Activity
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.r9meter.model.MeterModel
import com.r9meter.net.MeterServer
import com.r9meter.ui.Col
import com.r9meter.ui.Themes
import com.r9meter.ui.ComboLayout
import com.r9meter.ui.ComboScene
import com.r9meter.ui.HistoryView
import com.r9meter.ui.LayoutHost
import com.r9meter.ui.LevelsView
import com.r9meter.ui.LoudnessView
import com.r9meter.ui.MeterView
import com.r9meter.ui.Prefs
import com.r9meter.ui.SoundFieldView
import com.r9meter.ui.SpectrogramView
import com.r9meter.ui.SpectrumView
import com.r9meter.ui.makeButton
import com.r9meter.ui.showHistoryOptions
import com.r9meter.ui.showLevelsOptions
import com.r9meter.ui.showLoudnessOptions
import com.r9meter.ui.showSoundFieldOptions
import com.r9meter.ui.showSpectrogramOptions
import com.r9meter.ui.showSpectrumOptions
import com.r9meter.ui.showVuOptions
import com.r9meter.ui.showWaveformOptions
import com.r9meter.ui.showOscilloscopeOptions
import com.r9meter.ui.showTargetsDialog
import com.r9meter.ui.showAppSettings
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : Activity(), Choreographer.FrameCallback {
    private val server by lazy { MeterServer(Prefs.listenPort) }
    private lateinit var host: LayoutHost
    private lateinit var status: TextView
    private lateinit var layoutName: TextView
    private lateinit var pauseBtn: TextView
    private lateinit var holdBtn: TextView
    private lateinit var combo: ComboScene
    private var wifiLock: WifiManager.WifiLock? = null
    private var lastHeader = ""
    private var frameCount = 0
    private var lastFrameNanos = 0L
    private var lastLayoutsSeq = -1L
    private var lastThemesSeq = 0L
    private var currentPreset = JSONObject()
    private var lastPanelsKey = ""
    private var wasConnected = false
    private var layouts: JSONObject = JSONObject()
    private var activeLayout = 0

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        Themes.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        // 마지막으로 받은 레이아웃 (없으면 기본값)
        loadLayouts(Prefs.layoutsJson.ifEmpty { DEFAULT_LAYOUTS })
        server.start()
    }

    /** 화면 전체를 만듦. 테마가 바뀌면 다시 호출 (서버 연결은 그대로) */
    private fun buildUi() {
        lastHeader = ""
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Col.BG) }

        // 헤더 한 줄: ● · ◀ 레이아웃 이름 ▶ · Reset Pause Hold · ⚙
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8f), dp(4f), dp(4f), dp(4f)) }
        fun plain(t: String, size: Float, onClick: () -> Unit) = TextView(this).apply {
            text = t; textSize = size; setTextColor(Col.LEVEL); gravity = Gravity.CENTER; isSingleLine = true
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f)); setOnClickListener { onClick() }
        }
        // 연결 상태: 점만 (끊겼을 때만 PC에 넣을 주소를 작게 표시)
        status = TextView(this).apply {
            textSize = 11f; isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
            setOnClickListener { android.widget.Toast.makeText(this@MainActivity, statusDetail(), android.widget.Toast.LENGTH_LONG).show() }
        }
        top.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        top.addView(plain("◀", 13f) { switchLayout(-1) })
        // 가운데 이름을 누르면 패널 조합 화면
        layoutName = TextView(this).apply {
            setTextColor(Col.TEXT); textSize = 13f; gravity = Gravity.CENTER; isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(2f), dp(8f), dp(2f), dp(8f))
            setOnClickListener { openCombo() }
        }
        top.addView(layoutName, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(plain("▶", 13f) { switchLayout(+1) })
        fun small(t: String, onClick: () -> Unit) = makeButton(t, onClick).apply {
            textSize = 12f; isSingleLine = true; setPadding(dp(9f), dp(6f), dp(9f), dp(6f))
        }
        val resetBtn = small("Reset") { server.sendCommand("reset"); MeterModel.history.clear() }
        pauseBtn = small("Pause") { server.sendCommand(if (MeterModel.state.paused) "resume" else "pause") }
        holdBtn = small("Hold") { server.sendState(JSONObject().put("hold", !MeterModel.state.hold)) }
        for (b in listOf(resetBtn, pauseBtn, holdBtn))
            top.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(4f) })
        top.addView(plain("⚙", 15f) {
            showAppSettings(onChanged = { applyPowerSettings(); server.restart(Prefs.listenPort) }, onTheme = { name ->
                applyTheme(name)
                server.sendState(JSONObject().put("themeActive", name)) // PC 플러그인도 기억
            })
        }.apply { setTextColor(Col.DIM) })
        root.addView(top)

        host = LayoutHost(this) { id -> createMeter(id) }
        root.addView(host, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            setMargins(dp(4f), 0, dp(4f), dp(4f))
        })
        combo = ComboScene(this, onCombo = { ids ->
            Prefs.combo = ids.joinToString(",")
            applyActive()
        }, onPreset = { i ->
            Prefs.combo = ""
            selectLayout(i)
        })
        val frame = FrameLayout(this)
        frame.addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(combo, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(frame)
        window.decorView.setBackgroundColor(Col.BG)
    }

    /** 테마 적용: 색을 바꾸고 화면을 다시 만듦 */
    private fun applyTheme(name: String) {
        Prefs.theme = name
        Themes.applyActive()
        buildUi()
        applyActive()
    }

    private fun createMeter(id: String): MeterView = when (id) {
        "loudness", "loudnessCompact" -> LoudnessView(this, { showTargetsDialog(server) }, { showLoudnessOptions(server) })
        "levels" -> LevelsView(this) { showLevelsOptions(server) }
        "history" -> HistoryView(this) { showHistoryOptions() }
        "spectrum" -> SpectrumView(this) { showSpectrumOptions(server) }
        "spectrogram" -> SpectrogramView(this) { showSpectrogramOptions(server) }
        "soundfield" -> SoundFieldView(this) { showSoundFieldOptions(server) }
        "vu" -> com.r9meter.ui.VuView(this) { showVuOptions() }
        "waveform" -> com.r9meter.ui.WaveformView(this) { showWaveformOptions() }
        "oscilloscope" -> com.r9meter.ui.OscilloscopeView(this) { showOscilloscopeOptions(server) }
        else -> LoudnessView(this, { showTargetsDialog(server) }, { showLoudnessOptions(server) })
    }

    private fun loadLayouts(json: String) {
        layouts = runCatching { JSONObject(json) }.getOrElse { JSONObject(DEFAULT_LAYOUTS) }
        if ((layouts.optJSONArray("presets") ?: JSONArray()).length() == 0) layouts = JSONObject(DEFAULT_LAYOUTS)
        val n = layouts.optJSONArray("presets")?.length() ?: 1
        activeLayout = layouts.optInt("active", 0).coerceIn(0, n - 1)
        applyActive()
    }

    private fun applyActive() {
        val ids = ComboLayout.parse(Prefs.combo)
        if (ids.isNotEmpty()) {
            layoutName.text = "조합"
            currentPreset = ComboLayout.build(ids)
            host.apply(currentPreset)
            return
        }
        val p = layouts.optJSONArray("presets")?.optJSONObject(activeLayout) ?: return
        layoutName.text = p.optString("name", "Layout")
        currentPreset = p
        host.apply(p)
    }

    private fun currentPanels(): Set<String> {
        val ids = ComboLayout.parse(Prefs.combo)
        if (ids.isNotEmpty()) return ids.toSet()
        return ComboLayout.idsOf(layouts.optJSONArray("presets")?.optJSONObject(activeLayout))
    }

    private fun openCombo() {
        combo.open(currentPanels(), layouts.optJSONArray("presets"), if (Prefs.combo.isEmpty()) activeLayout else -1)
    }

    override fun onBackPressed() {
        if (combo.visibility == View.VISIBLE) combo.visibility = View.GONE else super.onBackPressed()
    }

    private fun switchLayout(delta: Int) {
        val n = layouts.optJSONArray("presets")?.length() ?: return
        if (n == 0) return
        // 조합을 보고 있었다면 ◀ ▶는 지금 프리셋부터 다시 시작
        val wasCombo = Prefs.combo.isNotEmpty()
        Prefs.combo = ""
        selectLayout(if (wasCombo) activeLayout else (activeLayout + delta + n) % n)
    }

    private fun selectLayout(i: Int) {
        val n = layouts.optJSONArray("presets")?.length() ?: return
        if (n == 0) return
        activeLayout = i.coerceIn(0, n - 1)
        layouts.put("active", activeLayout)
        Prefs.layoutsJson = layouts.toString()
        applyActive()
        server.sendState(JSONObject().put("layoutActive", activeLayout)) // PC 플러그인도 기억
    }

    // ---- 렌더 루프: 바뀐 패널만 다시 그림 ----
    override fun doFrame(frameTimeNanos: Long) {
        Choreographer.getInstance().postFrameCallback(this)
        // 기본 30fps: 화면 주사율(60Hz) 프레임을 하나 걸러 그림 → GPU·CPU 부담과 발열 절반
        val minInterval = if (Prefs.fps60) 0L else 30_000_000L
        if (lastFrameNanos != 0L && frameTimeNanos - lastFrameNanos < minInterval) return
        val dt = if (lastFrameNanos == 0L) 1f / 30f else ((frameTimeNanos - lastFrameNanos) / 1e9f).coerceIn(0.001f, 0.1f)
        lastFrameNanos = frameTimeNanos
        if (MeterModel.layoutsSeq != lastLayoutsSeq) {
            lastLayoutsSeq = MeterModel.layoutsSeq
            if (MeterModel.layoutsJson.isNotEmpty()) {
                Prefs.layoutsJson = MeterModel.layoutsJson
                loadLayouts(MeterModel.layoutsJson)
            }
        }
        if (MeterModel.themesSeq != lastThemesSeq) {
            lastThemesSeq = MeterModel.themesSeq
            runCatching {
                val o = JSONObject(MeterModel.themesJson)
                val custom = (o.optJSONArray("custom") ?: JSONArray()).toString()
                val active = o.optString("active", Prefs.theme)
                if (custom != Prefs.customThemes || active != Prefs.theme) { // 같으면 화면을 다시 만들지 않음
                    Prefs.customThemes = custom
                    Themes.reloadCustom()
                    applyTheme(active)
                }
            }
            return
        }
        if (combo.visibility == View.VISIBLE) return // 조합 화면이 덮고 있으면 미터는 쉬게
        for (m in host.visibleMeters) {
            if (m.needsRedraw()) { m.frameDt = dt; m.invalidate() }
        }
        if (++frameCount % 10 == 0) { updateHeader(); syncPanels() }
    }

    /** 화면에 있는 패널만 PC가 보내도록 알림 (R9 수신·발열 부담 감소) */
    private fun syncPanels() {
        val conn = MeterModel.connected
        val ids = ComboLayout.idsOf(currentPreset).toMutableSet()
        if ("spectrum" in ids && Prefs.specWaterfall) ids.add("spectrogram")
        if ("soundfield" in ids && Prefs.sfColor == 2) ids.add("bandpoints")
        if ("soundfield" in ids && (Prefs.sfColor == 1 || Prefs.sfCorr == 1)) ids.add("scope")
        val key = ids.sorted().joinToString(",")
        if (conn && (!wasConnected || key != lastPanelsKey)) {
            server.sendCommand(JSONObject().put("cmd", "panels").put("ids", JSONArray(ids.toList())))
            lastPanelsKey = key
        }
        wasConnected = conn
    }

    private fun updateHeader() {
        val st = MeterModel.state
        val conn = if (MeterModel.connected) "● 연결됨  ${MeterModel.peer}"
                   else "○ 대기 — PC에서 ${localIp()} : ${server.port}"
        val key = "$conn|${MeterModel.presetName}|${st.paused}|${st.hold}"
        if (key == lastHeader) return
        lastHeader = key
        // 연결되면 초록 점만, 끊기면 회색 점 + PC에 넣을 주소
        status.text = if (MeterModel.connected) "●" else "○ ${localIp()}"
        status.setTextColor(if (MeterModel.connected) Col.GREEN else Col.DIM)
        pauseBtn.text = if (st.paused) "Resume" else "Pause"
        pauseBtn.setTextColor(if (st.paused) Col.YELLOW else Col.TEXT)
        holdBtn.setTextColor(if (st.hold) Col.GREEN else Col.DIM)
    }

    private fun statusDetail(): String =
        if (MeterModel.connected) "연결됨 — ${MeterModel.peer}" else "대기 중 — PC 플러그인에 ${localIp()} : ${server.port} 입력"

    private fun localIp(): String = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .map { it.hostAddress ?: "" }
            .firstOrNull { it.isNotEmpty() } ?: "?"
    }.getOrDefault("?")

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        applyPowerSettings()
        lastFrameNanos = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    /** 저지연 WiFi: 끊김이 있을 때만 켜도록 (켜면 전력·발열 증가) */
    private fun applyPowerSettings() {
        runCatching {
            if (Prefs.lowLatencyWifi) {
                if (wifiLock == null) {
                    val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                    wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "R9Meter").apply { setReferenceCounted(false) }
                }
                wifiLock?.acquire()
            } else wifiLock?.release()
        }
    }

    override fun onPause() {
        super.onPause()
        Choreographer.getInstance().removeFrameCallback(this)
        runCatching { wifiLock?.release() }
    }

    override fun onDestroy() {
        server.stop()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        }
    }

    companion object {
        /** 플러그인 Layouts.h 기본값과 동일 */
        private const val DEFAULT_LAYOUTS = """{"active":0,"presets":[
 {"name":"종합","rows":[{"weight":1.1,"split":0.62,"cells":["loudnessCompact","levels"]},{"weight":0.9,"cells":["history"]},{"weight":1.0,"cells":["spectrum"]}]},
 {"name":"Loudness","rows":[{"weight":1.4,"cells":["loudness"]},{"weight":1.0,"cells":["history"]}]},
 {"name":"믹스 체크","rows":[{"weight":1.0,"cells":["spectrum"]},{"weight":1.0,"cells":["spectrogram"]},{"weight":1.0,"split":0.62,"cells":["soundfield","levels"]}]},
 {"name":"전체","rows":[{"weight":1.0,"split":0.62,"cells":["loudnessCompact","levels"]},{"weight":0.8,"cells":["spectrum"]},{"weight":0.9,"split":0.5,"cells":["soundfield","history"]}]}
]}"""
    }
}
