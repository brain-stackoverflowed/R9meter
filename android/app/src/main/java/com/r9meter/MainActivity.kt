package com.r9meter

import android.app.Activity
import android.graphics.drawable.GradientDrawable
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
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.r9meter.model.MeterModel
import com.r9meter.net.MeterServer
import com.r9meter.ui.Col
import com.r9meter.ui.HistoryView
import com.r9meter.ui.LevelsView
import com.r9meter.ui.LoudnessView
import com.r9meter.ui.Prefs
import com.r9meter.ui.makeButton
import com.r9meter.ui.showHistoryOptions
import com.r9meter.ui.showLevelsOptions
import com.r9meter.ui.showLoudnessOptions
import com.r9meter.ui.showTargetsDialog
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : Activity(), Choreographer.FrameCallback {
    private val server = MeterServer()
    private lateinit var pager: ViewPager2
    private lateinit var status: TextView
    private lateinit var presetBtn: TextView
    private lateinit var pauseBtn: TextView
    private lateinit var holdBtn: TextView
    private val tabs = ArrayList<TextView>()
    private val pageMeters = ArrayList<List<View>>() // 페이지별로 매 프레임 다시 그릴 뷰
    private var lastHeader = ""
    private var frameCount = 0

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Col.BG)
        }

        // ---- 헤더: 연결 상태 / 프리셋 / Reset / Pause / Hold ----
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(8f), dp(10f), dp(6f))
        }
        status = TextView(this).apply { setTextColor(Col.DIM); textSize = 13f }
        presetBtn = makeButton("EBU R128") { showTargetsDialog(server) }
        val resetBtn = makeButton("Reset") { server.sendCommand("reset"); MeterModel.history.clear() }
        pauseBtn = makeButton("Pause") { server.sendCommand(if (MeterModel.state.paused) "resume" else "pause") }
        holdBtn = makeButton("Hold") {
            server.sendState(org.json.JSONObject().put("hold", !MeterModel.state.hold))
        }
        // 1줄: 연결 상태, 2줄: 프리셋(넓게) + Reset / Pause / Hold
        status.setPadding(dp(10f), dp(8f), dp(10f), 0)
        root.addView(status)
        presetBtn.apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        header.addView(presetBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        for (b in listOf(resetBtn, pauseBtn, holdBtn)) {
            header.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6f) })
        }
        root.addView(header)

        // ---- 탭 ----
        val tabRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(6f), 0, dp(6f), dp(4f)) }
        listOf("종합", "Loudness", "History", "Levels").forEachIndexed { i, name ->
            val t = TextView(this).apply {
                text = name; textSize = 15f; gravity = Gravity.CENTER
                setPadding(0, dp(8f), 0, dp(8f))
                setOnClickListener { pager.currentItem = i }
            }
            tabs.add(t)
            tabRow.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(tabRow)

        // ---- 페이지 ----
        val pages = buildPages()
        pager = ViewPager2(this).apply {
            adapter = PagesAdapter(pages)
            offscreenPageLimit = pages.size
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) = updateTabs(position)
            })
        }
        root.addView(pager, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        updateTabs(0)

        server.start()
    }

    private fun buildPages(): List<View> {
        // 1) 종합: Levels + Loudness 수치 / History
        val ovLevels = LevelsView(this, compact = true)
        val ovLoud = LoudnessView(this, compact = true)
        val ovHist = HistoryView(this, compact = true)
        val overview = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6f), dp(4f), dp(6f), dp(6f))
            val top = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            top.addView(ovLevels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.36f).apply { marginEnd = dp(6f) })
            top.addView(ovLoud, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.64f))
            addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.52f))
            addView(ovHist, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.48f).apply { topMargin = dp(6f) })
        }
        pageMeters.add(listOf(ovLevels, ovLoud, ovHist))

        // 2) Loudness 3) History 4) Levels — 각각 전체 화면 + 옵션(⚙) 버튼
        val loud = LoudnessView(this)
        val hist = HistoryView(this)
        val lev = LevelsView(this)
        pageMeters.add(listOf(loud))
        pageMeters.add(listOf(hist))
        pageMeters.add(listOf(lev))

        return listOf(
            overview,
            withGear(loud) { showLoudnessOptions(server) },
            withGear(hist) { showHistoryOptions() },
            withGear(lev) { showLevelsOptions(server) },
        )
    }

    private fun withGear(content: View, onGear: () -> Unit): View = FrameLayout(this).apply {
        setPadding(dp(6f), dp(4f), dp(6f), dp(6f))
        addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val gear = makeButton("⚙", onGear).apply { textSize = 18f }
        addView(gear, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END).apply { setMargins(0, dp(6f), dp(6f), 0) })
    }

    private fun updateTabs(sel: Int) {
        tabs.forEachIndexed { i, t ->
            t.setTextColor(if (i == sel) Col.TEXT else Col.DIM)
            t.background = if (i == sel) GradientDrawable().apply {
                cornerRadius = dp(8f).toFloat(); setColor(0xFF1E232C.toInt())
            } else null
        }
    }

    // ---- 렌더 루프: 화면 주사율에 맞춰 현재 페이지만 다시 그림 ----
    override fun doFrame(frameTimeNanos: Long) {
        val page = if (::pager.isInitialized) pager.currentItem else 0
        pageMeters.getOrNull(page)?.forEach { it.invalidate() }
        if (++frameCount % 10 == 0) updateHeader()
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun updateHeader() {
        val st = MeterModel.state
        val conn = if (MeterModel.connected) "● 연결됨  ${MeterModel.peer}"
                   else "○ 대기 중 — PC에서 ${localIp()} : ${MeterServer.DEFAULT_PORT}"
        val key = "$conn|${MeterModel.presetName}|${st.paused}|${st.hold}"
        if (key == lastHeader) return
        lastHeader = key
        status.text = conn
        status.setTextColor(if (MeterModel.connected) Col.GREEN else Col.DIM)
        presetBtn.text = MeterModel.presetName
        pauseBtn.text = if (st.paused) "Resume" else "Pause"
        pauseBtn.setTextColor(if (st.paused) Col.YELLOW else Col.TEXT)
        holdBtn.setTextColor(if (st.hold) Col.GREEN else Col.DIM)
    }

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
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onPause() {
        super.onPause()
        Choreographer.getInstance().removeFrameCallback(this)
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

    /** 미리 만든 페이지 뷰를 그대로 쓰는 어댑터 (페이지마다 viewType이 달라 재활용되지 않음) */
    private class PagesAdapter(private val pages: List<View>) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = pages.size
        override fun getItemViewType(position: Int) = position
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v = pages[viewType]
            (v.parent as? ViewGroup)?.removeView(v)
            v.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            return object : RecyclerView.ViewHolder(v) {}
        }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {}
    }
}
