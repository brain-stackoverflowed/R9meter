package com.r9meter.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

/**
 * 패널 틀: [⚙  제목 ⤢] 머리 + 미터.
 *  - 제목을 누르면 크게/원래대로 (큰 삼각형 버튼 없음)
 *  - 톱니는 중간 크기 이상에서만. 작은 패널은 머리도 얇게
 *  - 크기 단계(작음/중간/큼)를 정해 미터에 알려줌 → 미터가 표시할 정보를 고름
 */
@SuppressLint("ViewConstructor")
class PanelFrame(ctx: Context, val meter: MeterView, private val onMaximize: (PanelFrame) -> Unit) : LinearLayout(ctx) {
    private val d = resources.displayMetrics.density
    var maximized = false
        set(v) { field = v; updateClass(width, height) }

    private val header = FrameLayout(ctx)
    private val gear = TextView(ctx).apply {
        text = "⚙"; textSize = 14f; setTextColor(Col.DIM); gravity = Gravity.CENTER
        setOnClickListener { meter.showOptions() }
    }
    private val title = TextView(ctx).apply {
        textSize = 14f; setTextColor(Col.TEXT); gravity = Gravity.CENTER
        typeface = Paints.bold
        isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
        val dim = Col.DIM and 0x00FFFFFF or 0x99000000.toInt()
        text = android.text.SpannableString("${meter.title}  ⤢").apply {
            setSpan(android.text.style.ForegroundColorSpan(dim), meter.title.length, length, 0)
            setSpan(android.text.style.RelativeSizeSpan(0.75f), meter.title.length, length, 0)
        }
        setOnClickListener { onMaximize(this@PanelFrame) }
    }

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(Col.PANEL); setStroke((Themes.borderWidth * d).toInt(), Col.PANEL_BORDER); cornerRadius = Themes.radius * d
        }
        setPadding((1 * d).toInt(), 0, (1 * d).toInt(), (1 * d).toInt())
        header.addView(title, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            marginStart = (34 * d).toInt(); marginEnd = (34 * d).toInt()
        })
        header.addView(gear, FrameLayout.LayoutParams((34 * d).toInt(), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START))
        addView(header, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (28 * d).toInt()))
        addView(meter, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateClass(w, h)
    }

    private fun updateClass(w: Int, h: Int) {
        if (w == 0 || h == 0) return
        val wd = w / d; val hd = h / d
        val cls = when {
            maximized || (hd >= 420f && wd >= 300f) -> MeterView.LARGE
            hd < 180f || wd < 200f -> MeterView.SMALL
            else -> MeterView.MEDIUM
        }
        meter.sizeClass = cls
        val small = cls == MeterView.SMALL
        val hh = ((if (small) 20 else 28) * d).toInt()
        gear.visibility = if (small) View.GONE else View.VISIBLE
        title.textSize = if (small) 11f else 14f
        val lp = header.layoutParams
        if (lp.height != hh) { lp.height = hh; post { header.requestLayout() } }
    }
}

/**
 * 레이아웃 JSON(플러그인에서 받음)대로 패널을 배치.
 *  {"rows":[{"weight":1,"split":0.6,"cells":["loudnessCompact","levels"]}, ...]}
 */
@SuppressLint("ViewConstructor")
class LayoutHost(ctx: Context, private val factory: (String) -> MeterView) : FrameLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    val frames = ArrayList<PanelFrame>()
    private var maximized: PanelFrame? = null
    private var currentKey = ""

    init { addView(grid, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }

    /** 화면에 보이는 미터들 (렌더 루프용) */
    val visibleMeters: List<MeterView>
        get() = maximized?.let { listOf(it.meter) } ?: frames.map { it.meter }

    fun apply(preset: JSONObject) {
        val key = preset.toString()
        if (key == currentKey) return
        currentKey = key
        grid.removeAllViews()
        frames.clear()
        maximized = null
        val gap = (4 * d).toInt()
        val rows = preset.optJSONArray("rows") ?: return
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val cells = row.optJSONArray("cells") ?: continue
            val split = row.optDouble("split", 0.5).toFloat().coerceIn(0.15f, 0.85f)
            val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val n = minOf(cells.length(), 2)
            for (k in 0 until n) {
                val frame = PanelFrame(context, factory(cells.getString(k))) { toggleMaximize(it) }
                frames.add(frame)
                val w = if (n == 1) 1f else if (k == 0) split else 1f - split
                line.addView(frame, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w).apply {
                    if (k == 1) marginStart = gap
                })
            }
            grid.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0,
                row.optDouble("weight", 1.0).toFloat().coerceIn(0.1f, 10f)).apply { if (i > 0) topMargin = gap })
        }
    }

    /**
     * 크게 보기: 뷰를 떼었다 붙이지 않고(무겁고 R9에서 멈춤 유발) 다른 패널만 GONE으로 숨김.
     */
    private fun toggleMaximize(f: PanelFrame) {
        val target = if (maximized === f) null else f
        for (i in 0 until grid.childCount) {
            val row = grid.getChildAt(i) as ViewGroup
            var rowHasTarget = false
            for (k in 0 until row.childCount) {
                val child = row.getChildAt(k)
                val show = target == null || child === target
                child.visibility = if (show) VISIBLE else GONE
                if (child === target) rowHasTarget = true
                (child.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                    if (k == 1) lp.marginStart = if (target == null) (4 * d).toInt() else 0
                }
            }
            row.visibility = if (target == null || rowHasTarget) VISIBLE else GONE
            (row.layoutParams as? LinearLayout.LayoutParams)?.topMargin = if (target == null && i > 0) (4 * d).toInt() else 0
        }
        frames.forEach { it.maximized = it === target }
        maximized = target
        grid.requestLayout()
    }

}
