package com.r9meter.ui

import android.content.Context
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import org.json.JSONArray
import org.json.JSONObject

/**
 * 테마 (MiniMeters처럼 색 + 컬러맵 + 디자인).
 * 기본 테마는 저장소의 themes/builtin.json (앱 assets와 플러그인에 같이 들어감).
 * 사용자 테마는 PC 플러그인의 "테마" 탭에서 만들고 R9에 보냄.
 *
 * 키: bg panel border plot trough grid guide tick text dim button accent level line histM histS histI red yellow green
 *     colormap [색...] (어두운 → 밝은), spectrumStyle 0 그라데이션 / 1 컬러맵, levelStyle 0 단색 / 1 컬러맵,
 *     radius (패널 모서리 dp), borderWidth (패널 테두리 dp)
 */
object Themes {
    var builtin: List<JSONObject> = emptyList()
        private set
    var custom: List<JSONObject> = emptyList()
        private set

    var colormap: IntArray = intArrayOf(0xFF0A0B0D.toInt(), 0xFFFFFFFF.toInt())
        private set
    var spectrumStyle = 0
        private set
    var levelStyle = 0
        private set
    var radius = 4f
        private set
    var borderWidth = 1f
        private set
    var currentName = "Insight"
        private set

    fun init(ctx: Context) {
        builtin = runCatching {
            val txt = ctx.assets.open("builtin.json").bufferedReader().use { it.readText() }
            val arr = JSONObject(txt).getJSONArray("themes")
            List(arr.length()) { arr.getJSONObject(it) }
        }.getOrDefault(emptyList())
        reloadCustom()
        applyActive()
    }

    fun reloadCustom() {
        custom = runCatching {
            val arr = JSONArray(Prefs.customThemes)
            List(arr.length()) { arr.getJSONObject(it) }
        }.getOrDefault(emptyList())
    }

    fun all(): List<JSONObject> = builtin + custom
    fun names(): List<String> = all().map { it.optString("name") }

    fun applyActive() {
        val t = all().firstOrNull { it.optString("name") == Prefs.theme } ?: builtin.firstOrNull() ?: return
        apply(t)
    }

    private fun color(t: JSONObject, key: String, def: Int): Int =
        runCatching { Color.parseColor(t.getString(key)) }.getOrDefault(def)

    private fun blend(a: Int, b: Int, f: Float): Int {
        fun ch(s: Int) = (((a shr s) and 0xFF) * (1 - f) + ((b shr s) and 0xFF) * f).toInt()
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    fun apply(t: JSONObject) {
        currentName = t.optString("name", "Insight")
        Col.BG = color(t, "bg", Col.BG)
        Col.PANEL = color(t, "panel", Col.PANEL)
        Col.PANEL_BORDER = color(t, "border", Col.PANEL_BORDER)
        Col.PLOT = color(t, "plot", Col.PLOT)
        Col.TROUGH = color(t, "trough", Col.TROUGH)
        Col.GRID = color(t, "grid", Col.GRID)
        Col.GUIDE = color(t, "guide", Col.GUIDE)
        Col.TICK = color(t, "tick", Col.TICK)
        Col.TEXT = color(t, "text", Col.TEXT)
        Col.DIM = color(t, "dim", Col.DIM)
        Col.BUTTON = color(t, "button", Col.BUTTON)
        Col.ACCENT = color(t, "accent", Col.ACCENT)
        Col.LEVEL = color(t, "level", Col.LEVEL)
        Col.LINE = color(t, "line", Col.LINE)
        Col.HIST_M = color(t, "histM", Col.HIST_M)
        Col.HIST_S = color(t, "histS", Col.HIST_S)
        Col.HIST_I = color(t, "histI", Col.HIST_I)
        Col.RED = color(t, "red", Col.RED)
        Col.YELLOW = color(t, "yellow", Col.YELLOW)
        Col.GREEN = color(t, "green", Col.GREEN)
        Col.TROUGH_YELLOW = blend(Col.TROUGH, Col.YELLOW, 0.05f)
        Col.TROUGH_RED = blend(Col.TROUGH, Col.RED, 0.06f)
        Col.FILL = blend(Col.PLOT, Col.LINE, 0.12f)
        val cm = t.optJSONArray("colormap")
        if (cm != null && cm.length() >= 2) {
            colormap = IntArray(cm.length()) { i -> runCatching { Color.parseColor(cm.getString(i)) }.getOrDefault(Color.GRAY) }
        }
        spectrumStyle = t.optInt("spectrumStyle", 0)
        levelStyle = t.optInt("levelStyle", 0)
        radius = t.optDouble("radius", 4.0).toFloat().coerceIn(0f, 16f)
        borderWidth = t.optDouble("borderWidth", 1.0).toFloat().coerceIn(0f, 4f)
    }

    /** 컬러맵 t(0..1) → 색 */
    fun mapColor(t: Float): Int {
        val cm = colormap
        val pos = t.coerceIn(0f, 1f) * (cm.size - 1)
        val i = pos.toInt().coerceIn(0, cm.size - 2)
        return blend(cm[i], cm[i + 1], pos - i)
    }

    /**
     * 세로 컬러맵 셰이더 (bottom = from, top = 1). from으로 너무 어두운 앞부분을 건너뜀.
     */
    fun verticalShader(top: Float, bottom: Float, from: Float = 0f, alpha: Int = 255): Shader {
        val n = 8
        val colors = IntArray(n) { k ->
            val c = mapColor(from + (1f - from) * (1f - k / (n - 1f)))
            (alpha shl 24) or (c and 0xFFFFFF)
        }
        val pos = FloatArray(n) { it / (n - 1f) }
        return LinearGradient(0f, top, 0f, bottom, colors, pos, Shader.TileMode.CLAMP)
    }
}
