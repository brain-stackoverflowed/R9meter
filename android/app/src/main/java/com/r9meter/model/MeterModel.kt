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
    val measureWhenStopped: Boolean = true,
    val paused: Boolean = false,
    val measuring: Boolean = true,
    val spectrumType: Int = 0,
    val spectrumAvgMs: Float = 0f,
    val fftSize: Int = 8192,
    val windowType: Int = 0,
    val overlap: Float = 0.75f,
    val polarDetection: Int = 0,
    val sgFftSize: Int = 4096,
    val sgOverlap: Float = 0.75f,
    val scopeFollow: Boolean = true,
    val specPoints: Int = 512,
    val sgBins: Int = 1024,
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
            measureWhenStopped = o.optBoolean("measureStopped", old.measureWhenStopped),
            paused = o.optBoolean("paused", old.paused),
            measuring = o.optBoolean("measuring", old.measuring),
            spectrumType = o.optInt("spectrumType", old.spectrumType),
            spectrumAvgMs = o.optDouble("spectrumAvgMs", old.spectrumAvgMs.toDouble()).toFloat(),
            fftSize = o.optInt("fftSize", old.fftSize),
            windowType = o.optInt("windowType", old.windowType),
            overlap = o.optDouble("overlap", old.overlap.toDouble()).toFloat(),
            polarDetection = o.optInt("polarDetection", old.polarDetection),
            sgFftSize = o.optInt("sgFftSize", old.sgFftSize),
            sgOverlap = o.optDouble("sgOverlap", old.sgOverlap.toDouble()).toFloat(),
            scopeFollow = o.optBoolean("scopeFollow", old.scopeFollow),
            specPoints = o.optInt("specPoints", old.specPoints),
            sgBins = o.optInt("sgBins", old.sgBins),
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

/** Spectrum 한 프레임. type 0 = Linear(로그 간격 점), 1~3 = 밴드(centers 사용). 두 개를 번갈아 재사용 (GC 방지) */
class SpectrumFrame {
    var type = 0
    var fMin = 20f
    var fMax = 20000f
    var n = 0
    var centers = FloatArray(64)
    var db = FloatArray(256)
    fun ensure(count: Int) {
        if (db.size < count) db = FloatArray(count)
        if (centers.size < count) centers = FloatArray(count)
        n = count
    }
}

/** Spectrogram 열 (각 0..255 = -120..0 dB). 최근 2048열 보관 */
class SpectrogramColumns {
    private val lock = Any()
    private val ring = Array(1024) { ByteArray(0) }
    var total = 0L
        private set
    @Volatile var fMin = 20f
    @Volatile var fMax = 20000f

    /** 수신 버퍼에서 바로 복사 (열마다 새 배열을 만들지 않음) */
    fun add(src: java.nio.ByteBuffer, n: Int) = synchronized(lock) {
        val slot = (total % ring.size).toInt()
        if (ring[slot].size != n) ring[slot] = ByteArray(n)
        src.get(ring[slot], 0, n)
        total++
    }

    /** since 이후의 새 열들을 순서대로 넘김. @return 새 total */
    fun forEachSince(since: Long, block: (ByteArray) -> Unit): Long = synchronized(lock) {
        val from = maxOf(since, total - ring.size)
        var k = from
        while (k < total) { block(ring[(k % ring.size).toInt()]); k++ }
        total
    }
}

/** Sound Field: 점은 화면 프레임 사이에 쌓아두고 한 번에 가져감 */
class SoundFieldData {
    private val lock = Any()
    private var pts = FloatArray(8192)
    private var n = 0
    @Volatile var correlation = 0f
    @Volatile var balance = 0f
    val polar = FloatArray(64)
    @Volatile var seq = 0L

    fun push(lr: FloatArray, count: Int, corr: Float, bal: Float) {
        synchronized(lock) {
            if (n + count * 2 > pts.size) n = 0 // 아무도 안 가져가면 버림
            System.arraycopy(lr, 0, pts, n, count * 2)
            n += count * 2
        }
        correlation = corr; balance = bal; seq++
    }

    /** dst에 복사하고 점 개수 반환 */
    fun take(dst: FloatArray): Int = synchronized(lock) {
        val c = minOf(n, dst.size)
        System.arraycopy(pts, 0, dst, 0, c)
        n = 0
        c / 2
    }
}

/**
 * VU · 파형 · 오실로스코프 · 3밴드 (0x0D, 30 Hz) + 대역별 Sound Field 점 (0x0E)
 * 네트워크 스레드가 쓰고 UI 스레드가 읽음.
 */
class ScopeData {
    private val lock = Any()
    /** VU 선형 (L, R, M, S) — 사인 RMS 기준 */
    val vu = FloatArray(4)
    private val peakAcc = FloatArray(4)
    /** 모노 저/중/고역 RMS (선형) */
    val bands = FloatArray(3)
    val bandCorr = FloatArray(3)
    @Volatile var seq = 0L

    // 파형 열 링: 열마다 11바이트 (L/R/M/S min,max ×127 + 3밴드 0..255 = −96..0 dB)
    val colSize = 11
    private val ringCols = 8192
    private val ring = ByteArray(ringCols * colSize)
    @Volatile var colTotal = 0L
        private set

    // 오실로스코프
    private val scopeBuf = FloatArray(1024)
    private var scopeN = 0
    @Volatile var period = 0
    @Volatile var sampleRate = 48000f
    @Volatile var scopeSeq = 0L

    // 대역 점
    private val bandPts = Array(3) { FloatArray(4096) }
    private val bandN = IntArray(3)
    @Volatile var bandSeq = 0L

    fun readFrame(p: java.nio.ByteBuffer) {
        val ver = p.get().toInt()
        if (ver < 1) return
        for (c in 0 until 4) vu[c] = p.float
        synchronized(lock) { for (c in 0 until 4) peakAcc[c] = maxOf(peakAcc[c], p.float) }
        for (b in 0 until 3) bands[b] = p.float
        for (b in 0 until 3) bandCorr[b] = p.float
        val nc = p.short.toInt() and 0xFFFF
        synchronized(lock) {
            for (k in 0 until nc) {
                val slot = ((colTotal % ringCols).toInt()) * colSize
                p.get(ring, slot, colSize)
                colTotal++
            }
        }
        val scale = p.float
        val per = p.int
        val n = p.short.toInt() and 0xFFFF
        synchronized(lock) {
            scopeN = minOf(n, scopeBuf.size)
            for (k in 0 until n) { val v = p.get() / 127f * scale; if (k < scopeBuf.size) scopeBuf[k] = v }
        }
        period = per
        if (p.remaining() >= 4) sampleRate = p.float
        scopeSeq++
        seq++
    }

    fun readBandPoints(p: java.nio.ByteBuffer) {
        synchronized(lock) {
            for (b in 0 until 3) {
                val n = p.short.toInt() and 0xFFFF
                val dst = bandPts[b]
                var c = bandN[b]
                if (c + n * 2 > dst.size) c = 0
                for (k in 0 until n * 2) { val v = p.short / 16384f; if (c < dst.size) dst[c++] = v }
                bandN[b] = c
            }
        }
        bandSeq++
    }

    /** 마지막 호출 이후 피크 (선형) */
    fun takePeaks(dst: FloatArray) = synchronized(lock) {
        for (c in 0 until 4) { dst[c] = peakAcc[c]; peakAcc[c] = 0f }
    }

    /** since 이후 새 열들. block(ring, offset). @return 새 total */
    fun forEachColumn(since: Long, block: (ByteArray, Int) -> Unit): Long = synchronized(lock) {
        var k = maxOf(since, colTotal - ringCols)
        while (k < colTotal) { block(ring, ((k % ringCols).toInt()) * colSize); k++ }
        colTotal
    }

    /** 오실로스코프 창 복사. @return 점 수 */
    fun copyScope(dst: FloatArray): Int = synchronized(lock) {
        val n = minOf(scopeN, dst.size)
        System.arraycopy(scopeBuf, 0, dst, 0, n)
        n
    }

    /** 대역 b(0 저 1 중 2 고)의 점을 dst에 (l,r 교대). @return 점 개수 */
    fun takeBand(b: Int, dst: FloatArray): Int = synchronized(lock) {
        val n = minOf(bandN[b], dst.size)
        System.arraycopy(bandPts[b], 0, dst, 0, n)
        bandN[b] = 0
        n / 2
    }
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

    private val spectrumFrames = arrayOf(SpectrumFrame(), SpectrumFrame())
    @Volatile var spectrum: SpectrumFrame? = null
        private set
    @Volatile var spectrumSeq = 0L
    /** 지금 화면이 안 쓰는 쪽 프레임 (네트워크 스레드가 채움) */
    fun spareSpectrum(): SpectrumFrame = if (spectrum === spectrumFrames[0]) spectrumFrames[1] else spectrumFrames[0]
    fun publishSpectrum(f: SpectrumFrame) { spectrum = f; spectrumSeq++ }
    val spectrogram = SpectrogramColumns()
    val soundField = SoundFieldData()
    val scope = ScopeData()
    /** 레이아웃 JSON (플러그인에서 받음) */
    @Volatile var layoutsJson: String = ""
    @Volatile var layoutsSeq = 0L
    /** 테마 JSON {"active":..., "custom":[...]} (플러그인에서 받음) */
    @Volatile var themesJson: String = ""
    @Volatile var themesSeq = 0L
    @Volatile var loudnessSeq = 0L
    @Volatile var levelsSeq = 0L

    // Levels: 60Hz로 들어오는 피크는 화면 프레임 사이에서 최대값으로 모아둠
    private val levelLock = Any()
    private var pendingPeak = FloatArray(10)
    val rms = FloatArray(10)
    @Volatile var levelChannels = 2
        private set
    @Volatile var lastLevelsNanos = 0L

    fun pushLevels(peaks: FloatArray, rmsValues: FloatArray, n: Int) {
        synchronized(levelLock) {
            for (c in 0 until n) pendingPeak[c] = maxOf(pendingPeak[c], peaks[c])
            levelChannels = n
        }
        for (c in 0 until n) rms[c] = rmsValues[c]
        lastLevelsNanos = System.nanoTime()
        levelsSeq++
    }

    /** 마지막 호출 이후 채널별 최대 true-peak (선형)을 dst에 복사. @return 채널 수 */
    fun takePeaks(dst: FloatArray): Int = synchronized(levelLock) {
        val n = minOf(levelChannels, dst.size)
        System.arraycopy(pendingPeak, 0, dst, 0, n)
        java.util.Arrays.fill(pendingPeak, 0f)
        n
    }

    val presetName: String
        get() {
            val s = state
            return presets.getOrNull(s.preset)?.name ?: "Custom"
        }

    val unit: String
        get() = presets.getOrNull(state.preset)?.unit ?: "LUFS"
}
