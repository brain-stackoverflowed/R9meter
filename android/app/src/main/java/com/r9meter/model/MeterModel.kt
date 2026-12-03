package com.r9meter.model

import org.json.JSONObject

data class Preset(
    val name: String,
    val loudnessTarget: Float,
    val tolerance: Float,
    val gate: String,
    val peakTarget: Float,
    val lraMin: Float,
    val lraMax: Float,
    val unit: String,
    val notes: String,
)

/** 플러그인과 동기화되는 설정 (플러그인이 원본, STATE 메시지로 받음) */
data class PluginState(
    val preset: Int = 6,
    val loudnessTarget: Float = -23f,
    val tolerance: Float = 0.5f,
    val peakTarget: Float = -1f,
    val lraMin: Float = 0f,
    val lraMax: Float = 30f,
    val gate: String = "program",
    val rmsIntegrationMs: Float = 300f,
    val hold: Boolean = true,
    val measureWhenStopped: Boolean = false,
    val paused: Boolean = false,
    val measuring: Boolean = true,
) {
    companion object {
        fun fromJson(o: JSONObject, old: PluginState) = PluginState(
            preset = o.optInt("preset", old.preset),
            loudnessTarget = o.optDouble("loudnessTarget", old.loudnessTarget.toDouble()).toFloat(),
            tolerance = o.optDouble("tolerance", old.tolerance.toDouble()).toFloat(),
            peakTarget = o.optDouble("peakTarget", old.peakTarget.toDouble()).toFloat(),
            lraMin = o.optDouble("lraMin", old.lraMin.toDouble()).toFloat(),
            lraMax = o.optDouble("lraMax", old.lraMax.toDouble()).toFloat(),
            gate = o.optString("gate", old.gate),
            rmsIntegrationMs = o.optDouble("rmsIntegrationMs", old.rmsIntegrationMs.toDouble()).toFloat(),
            hold = o.optBoolean("hold", old.hold),
            measureWhenStopped = o.optBoolean("measureWhenStopped", old.measureWhenStopped),
            paused = o.optBoolean("paused", old.paused),
            measuring = o.optBoolean("measuring", old.measuring),
        )
    }
}

class LoudnessFrame(
    val momentary: Float, val shortTerm: Float, val integrated: Float,
    val momentaryMax: Float, val lra: Float, val lraLow: Float, val lraHigh: Float,
    val truePeakMax: Float, val elapsed: Double, val paused: Boolean, val frozen: Boolean,
) {
    companion object {
        val EMPTY = LoudnessFrame(Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN, 0.0, false, false)
    }
}

/** 100ms 간격 M/S/I 히스토리. 네트워크 스레드가 쓰고 UI 스레드가 읽음. */
class History {
    private val lock = Any()
    private var m = FloatArray(36000)
    private var s = FloatArray(36000)
    private var i = FloatArray(36000)
    var size = 0
        private set

    fun clear() = synchronized(lock) { size = 0 }

    fun append(first: Int, pts: FloatArray, count: Int) = synchronized(lock) {
        if (first < size) size = first                       // 재전송: 그 지점부터 덮어씀
        while (size < first) put(Float.NaN, Float.NaN, Float.NaN) // 빠진 구간 (정상이라면 없음)
        for (k in 0 until count) put(pts[3 * k], pts[3 * k + 1], pts[3 * k + 2])
    }

    private fun put(a: Float, b: Float, c: Float) {
        if (size == m.size) {
            val n = m.size * 2
            m = m.copyOf(n); s = s.copyOf(n); i = i.copyOf(n)
        }
        m[size] = a; s[size] = b; i[size] = c
        size++
    }

    fun <T> read(block: (m: FloatArray, s: FloatArray, i: FloatArray, size: Int) -> T): T =
        synchronized(lock) { block(m, s, i, size) }
}

object MeterModel {
    const val HOP_SECONDS = 0.1

    @Volatile var connected = false
    @Volatile var peer = ""
    @Volatile var presets: List<Preset> = emptyList()
    @Volatile var state = PluginState()
    @Volatile var loudness = LoudnessFrame.EMPTY
    @Volatile var sampleRate = 48000.0
    @Volatile var channels = 2
    val history = History()

    // Levels: 60Hz로 들어오는 피크는 화면 프레임 사이에서 최대값으로 모아둠
    private val levelLock = Any()
    private var pendingPeak = FloatArray(10)
    @Volatile var rms = FloatArray(2)
        private set
    @Volatile var levelChannels = 2
        private set
    @Volatile var lastLevelsNanos = 0L

    fun pushLevels(peaks: FloatArray, rmsValues: FloatArray) {
        synchronized(levelLock) {
            if (pendingPeak.size < peaks.size) pendingPeak = FloatArray(peaks.size)
            for (c in peaks.indices) pendingPeak[c] = maxOf(pendingPeak[c], peaks[c])
            levelChannels = peaks.size
        }
        rms = rmsValues
        lastLevelsNanos = System.nanoTime()
    }

    /** 마지막 호출 이후 채널별 최대 true-peak (선형). */
    fun takePeaks(): FloatArray = synchronized(levelLock) {
        val out = pendingPeak.copyOf(levelChannels)
        java.util.Arrays.fill(pendingPeak, 0f)
        out
    }

    val presetName: String
        get() {
            val s = state
            return presets.getOrNull(s.preset)?.name ?: "Custom"
        }

    val unit: String
        get() = presets.getOrNull(state.preset)?.unit ?: "LUFS"
}
