package com.r9meter.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/**
 * 패널 조합 자동 배치 (Insight 2의 탭 선택처럼): 고른 기능만으로 행을 만듦.
 *  - Loudness + Levels → 한 줄 (0.62 : 0.38)
 *  - Sound Field → Levels가 남아 있으면 Levels와, 아니면 History와 한 줄
 *  - History · Spectrum · Spectrogram · Waveform → 각각 한 줄
 *  - VU + Oscilloscope → 한 줄 (하나만 있으면 한 줄 전체)
 */
object ComboLayout {
    val ORDER = listOf("loudness", "levels", "soundfield", "history", "spectrum", "spectrogram", "vu", "waveform", "oscilloscope")
    val NAMES = mapOf("loudness" to "Loudness", "levels" to "Levels", "soundfield" to "Sound Field",
        "history" to "History", "spectrum" to "Spectrum", "spectrogram" to "Spectrogram",
        "vu" to "VU", "waveform" to "Waveform", "oscilloscope" to "Oscilloscope")

    fun parse(s: String): List<String> = s.split(',').map { it.trim() }.filter { it in ORDER }.distinct()

    fun build(sel: Collection<String>): JSONObject {
        val ids = ORDER.filter { it in sel }
        val rows = JSONArray()
        fun row(weight: Double, vararg cells: String, split: Double = 0.5) {
            val o = JSONObject().put("weight", weight).put("cells", JSONArray(cells.toList()))
            if (cells.size == 2) o.put("split", split)
            rows.put(o)
        }
        val many = ids.size >= 4
        var levelsUsed = false
        var historyUsed = false
        if ("loudness" in ids) {
            if ("levels" in ids) { row(if (many) 1.1 else 1.4, "loudness", "levels", split = 0.62); levelsUsed = true }
            else row(if (many) 0.9 else 1.3, "loudness")
        }
        if ("soundfield" in ids) {
            when {
                "levels" in ids && !levelsUsed -> { row(1.0, "soundfield", "levels", split = 0.62); levelsUsed = true }
                "history" in ids -> { row(1.0, "soundfield", "history", split = 0.45); historyUsed = true }
                else -> row(1.0, "soundfield")
            }
        }
        if ("levels" in ids && !levelsUsed) {
            if ("history" in ids && !historyUsed) { row(0.9, "history", "levels", split = 0.68); historyUsed = true }
            else row(1.0, "levels")
        }
        if ("history" in ids && !historyUsed) row(0.9, "history")
        if ("spectrum" in ids) row(1.0, "spectrum")
        if ("spectrogram" in ids) row(1.0, "spectrogram")
        if ("waveform" in ids) row(0.8, "waveform")
        if ("vu" in ids && "oscilloscope" in ids) row(0.8, "vu", "oscilloscope", split = 0.5)
        else if ("vu" in ids) row(0.8, "vu")
        else if ("oscilloscope" in ids) row(0.8, "oscilloscope")
        return JSONObject().put("name", "조합").put("rows", rows)
    }

    /** 레이아웃 JSON에 들어 있는 패널 ID (loudnessCompact → loudness) */
    fun idsOf(preset: JSONObject?): Set<String> {
        val out = LinkedHashSet<String>()
        val rows = preset?.optJSONArray("rows") ?: return out
        for (i in 0 until rows.length()) {
            val cells = rows.optJSONObject(i)?.optJSONArray("cells") ?: continue
            for (k in 0 until cells.length()) {
                val id = cells.optString(k).let { if (it == "loudnessCompact") "loudness" else it }
                if (id in ORDER) out.add(id)
            }
        }
        return out
    }
}

/** 미리보기: 행/칸 비율대로 상자를 그림 */
@SuppressLint("ViewConstructor")
private class ComboPreview(act: Activity) : View(act) {
    private val dd = resources.displayMetrics.density
    var layout: JSONObject = JSONObject()
        set(v) { field = v; invalidate() }
    private val box = Paints.fill(Col.PANEL)
    private val border = Paints.stroke(Col.PANEL_BORDER, 1f * dd)
    private val txt = Paints.text(Col.TEXT, 12f * dd, Paints.bold, Paint.Align.CENTER)
    private val empty = Paints.text(Col.DIM, 13f * dd, align = Paint.Align.CENTER)
    private val r = RectF()

    override fun onDraw(c: Canvas) {
        val rows = layout.optJSONArray("rows")
        if (rows == null || rows.length() == 0) {
            c.drawText("기능을 하나 이상 고르세요", width / 2f, height / 2f, empty); return
        }
        var total = 0.0
        for (i in 0 until rows.length()) total += rows.getJSONObject(i).optDouble("weight", 1.0)
        val gap = 3f * dd
        var y = 0f
        val h = height - gap * (rows.length() - 1)
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val rh = (row.optDouble("weight", 1.0) / total * h).toFloat()
            val cells = row.getJSONArray("cells")
            val split = row.optDouble("split", 0.5).toFloat()
            var x = 0f
            for (k in 0 until cells.length()) {
                val w = if (cells.length() == 1) width.toFloat() else if (k == 0) (width - gap) * split else (width - gap) * (1 - split)
                r.set(x, y, x + w, y + rh)
                c.drawRoundRect(r, 4f * dd, 4f * dd, box); c.drawRoundRect(r, 4f * dd, 4f * dd, border)
                txt.fitTextSize("Spectrogram", w - 8f * dd, 12f * dd, 7f * dd)
                c.drawText(ComboLayout.NAMES[cells.getString(k)] ?: "", r.centerX(), r.centerY() + txt.textSize * 0.35f, txt)
                x += w + gap
            }
            y += rh + gap
        }
    }
}

/**
 * 레이아웃 이름(◀ ▶ 가운데)을 누르면 뜨는 전체 화면: 기능 토글 → 자동 배치 미리보기 → 완료.
 * 아래에는 PC 플러그인에 저장된 레이아웃도 고를 수 있게 둠.
 */
@SuppressLint("ViewConstructor")
class ComboScene(
    private val act: Activity,
    private val onCombo: (List<String>) -> Unit,
    private val onPreset: (Int) -> Unit,
) : FrameLayout(act) {
    private val dd = resources.displayMetrics.density
    private fun dp(v: Float) = (v * dd).toInt()
    private val selected = LinkedHashSet<String>()
    private val toggles = HashMap<String, TextView>()
    private val preview = ComboPreview(act)
    private val presetList = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }

    init {
        setBackgroundColor(Col.BG)
        isClickable = true // 뒤 패널로 터치가 새지 않게
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14f), dp(12f), dp(14f), dp(12f)) }

        val head = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(act).apply { text = "패널 조합"; textSize = 18f; setTextColor(Col.TEXT); typeface = Paints.bold },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(act.makeButton("취소") { visibility = GONE })
        head.addView(act.makeButton("완료") { done() }.apply { setTextColor(Col.GREEN) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8f) })
        col.addView(head)

        col.addView(label("필요한 기능을 고르면 자동으로 배치됩니다"))
        // 2열 토글 버튼
        var line: LinearLayout? = null
        ComboLayout.ORDER.forEachIndexed { i, id ->
            if (i % 2 == 0) {
                line = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
                col.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) })
            }
            val t = TextView(act).apply {
                text = ComboLayout.NAMES[id]; textSize = 15f; gravity = Gravity.CENTER
                setPadding(0, dp(12f), 0, dp(12f))
                setOnClickListener { if (!selected.remove(id)) selected.add(id); refresh() }
            }
            toggles[id] = t
            line!!.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i % 2 == 1) marginStart = dp(6f)
            })
        }

        col.addView(label("미리보기"))
        col.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300f)))

        col.addView(label("저장된 레이아웃 (PC 플러그인에서 편집)"))
        col.addView(presetList)

        addView(ScrollView(act).apply { addView(col) }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        visibility = GONE
    }

    private fun label(s: String) = TextView(act).apply { text = s; textSize = 13f; setTextColor(Col.DIM); setPadding(0, dp(16f), 0, dp(4f)) }

    private fun refresh() {
        for ((id, t) in toggles) {
            val on = id in selected
            t.setTextColor(if (on) Col.BG else Col.TEXT)
            t.background = GradientDrawable().apply { cornerRadius = 8f * dd; setColor(if (on) Col.LEVEL else Col.BUTTON) }
        }
        preview.layout = ComboLayout.build(selected)
    }

    private fun done() {
        if (selected.isEmpty()) return
        visibility = GONE
        onCombo(ComboLayout.ORDER.filter { it in selected })
    }

    /** current = 지금 화면에 보이는 패널, presets = PC 레이아웃 목록 */
    fun open(current: Set<String>, presets: JSONArray?, active: Int) {
        selected.clear(); selected.addAll(current)
        presetList.removeAllViews()
        if (presets != null) for (i in 0 until presets.length()) {
            val p = presets.optJSONObject(i) ?: continue
            val names = ComboLayout.idsOf(p).joinToString(" · ") { ComboLayout.NAMES[it] ?: it }
            val b = act.makeButton("${p.optString("name", "Layout")}   —   $names") { visibility = GONE; onPreset(i) }.apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START; textSize = 14f
                if (i == active) setTextColor(Col.GREEN)
            }
            presetList.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) })
        }
        refresh()
        visibility = VISIBLE
    }
}
