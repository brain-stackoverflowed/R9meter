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

/** 패널 틀: [⚙  제목  ⤢] 헤더 + 미터 (Insight 2와 같은 구성) */
@SuppressLint("ViewConstructor")
class PanelFrame(ctx: Context, val meter: MeterView, private val onMaximize: (PanelFrame) -> Unit) : LinearLayout(ctx) {
    private val d = resources.displayMetrics.density
    var maximized = false
        set(v) { field = v; maxIcon.invalidate() }

    private val maxIcon = object : View(ctx) {
        private val p = Paints.fill(Col.GREEN)
        private val path = Path()
        override fun onDraw(c: Canvas) {
            val s = minOf(width, height) * 0.38f
            val cx = width / 2f; val cy = height / 2f
            path.reset()
            if (!maximized) { // 바깥으로 향하는 두 삼각형
                path.moveTo(cx + s, cy - s); path.lineTo(cx + s * 0.1f, cy - s); path.lineTo(cx + s, cy - s * 0.1f); path.close()
                path.moveTo(cx - s, cy + s); path.lineTo(cx - s * 0.1f, cy + s); path.lineTo(cx - s, cy + s * 0.1f); path.close()
            } else { // 안쪽으로
                path.moveTo(cx + s * 0.15f, cy - s * 0.15f); path.lineTo(cx + s, cy - s * 0.15f); path.lineTo(cx + s * 0.15f, cy - s); path.close()
                path.moveTo(cx - s * 0.15f, cy + s * 0.15f); path.lineTo(cx - s, cy + s * 0.15f); path.lineTo(cx - s * 0.15f, cy + s); path.close()
            }
            c.drawPath(path, p)
        }
    }

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(Col.PANEL); setStroke((Themes.borderWidth * d).toInt(), Col.PANEL_BORDER); cornerRadius = Themes.radius * d
        }
        setPadding((1 * d).toInt(), 0, (1 * d).toInt(), (1 * d).toInt())
        val header = FrameLayout(ctx)
        val gear = TextView(ctx).apply {
            text = "⚙"; textSize = 16f; setTextColor(Col.DIM); gravity = Gravity.CENTER
            setOnClickListener { meter.showOptions() }
        }
        val title = TextView(ctx).apply {
            text = meter.title; textSize = 15f; setTextColor(Col.TEXT); gravity = Gravity.CENTER
            typeface = Paints.bold
        }
        maxIcon.setOnClickListener { onMaximize(this) }
        val hh = (30 * d).toInt()
        header.addView(title, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, hh))
        header.addView(gear, FrameLayout.LayoutParams(hh + (8 * d).toInt(), hh, Gravity.START))
        header.addView(maxIcon, FrameLayout.LayoutParams(hh, hh, Gravity.END))
        addView(header, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, hh))
        addView(meter, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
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
