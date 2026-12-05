package com.r9meter.net

import android.util.Log
import com.r9meter.model.LoudnessFrame
import com.r9meter.model.MeterModel
import com.r9meter.model.PluginState
import com.r9meter.model.Preset
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * R9 쪽 TCP 서버. PC의 VST 플러그인이 여기로 접속합니다.
 * 메시지: [u32 길이(LE, type 포함)][u8 type][payload]  — docs/PROTOCOL.md
 */
class MeterServer(port: Int = DEFAULT_PORT) {
    /** 지금 듣고 있는 포트 (앱 설정에서 바꿀 수 있음) */
    @Volatile var port: Int = port
        private set
    @Volatile private var generation = 0
    companion object {
        const val DEFAULT_PORT = 7777
        private const val TAG = "MeterServer"
        // PC → R9
        private const val HELLO = 0x01
        private const val LEVELS = 0x02
        private const val LOUDNESS = 0x03
        private const val STATE = 0x04
        private const val HISTORY_RESET = 0x05
        private const val SPECTRUM = 0x06
        private const val SPECTROGRAM = 0x07
        private const val SOUND_FIELD = 0x08
        private const val LAYOUT = 0x09
        private const val THEMES = 0x0C
        private const val SCOPE = 0x0D
        private const val BAND_POINTS = 0x0E
        // R9 → PC
        private const val SET_STATE = 0x81
        private const val COMMAND = 0x82
        private const val MAX_MESSAGE = 8 * 1024 * 1024
    }

    @Volatile private var running = false
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var client: Socket? = null
    @Volatile private var out: OutputStream? = null
    private val sender = Executors.newSingleThreadExecutor()
    private var lrBuf = FloatArray(2048)
    private val lvPeak = FloatArray(10)
    private val lvRms = FloatArray(10)

    fun start() {
        if (running) return
        running = true
        val gen = ++generation
        thread(name = "R9MeterAccept", isDaemon = true) { acceptLoop(gen) }
    }

    /** 포트를 바꿔 다시 듣기 (이전 접속은 끊김) */
    fun restart(newPort: Int) {
        if (newPort == port && running) return
        stop()
        port = newPort
        start()
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        runCatching { client?.close() }
    }

    private fun acceptLoop(gen: Int) {
        while (running && gen == generation) {
            try {
                ServerSocket().use { ss ->
                    ss.reuseAddress = true
                    ss.bind(InetSocketAddress(port))
                    serverSocket = ss
                    while (running && gen == generation) {
                        val s = ss.accept()
                        // 새 접속이 오면 이전 접속은 끊음 (플러그인 인스턴스 하나만 표시)
                        runCatching { client?.close() }
                        client = s
                        thread(name = "R9MeterClient", isDaemon = true) { handleClient(s) }
                    }
                }
            } catch (e: Exception) {
                if (running) {
                    Log.w(TAG, "server error: $e")
                    Thread.sleep(1000)
                }
            }
        }
    }

    private fun handleClient(s: Socket) {
        try {
            s.tcpNoDelay = true
            out = s.getOutputStream()
            MeterModel.peer = s.inetAddress?.hostAddress ?: ""
            MeterModel.connected = true
            val input = DataInputStream(BufferedInputStream(s.getInputStream(), 65536))
            val header = ByteArray(4)
            var buf = ByteArray(65536)
            while (running && !s.isClosed) {
                input.readFully(header)
                val len = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).int
                if (len <= 0 || len > MAX_MESSAGE) break
                if (buf.size < len) buf = ByteArray(len)
                input.readFully(buf, 0, len)
                val type = buf[0].toInt() and 0xFF
                val payload = ByteBuffer.wrap(buf, 1, len - 1).slice().order(ByteOrder.LITTLE_ENDIAN)
                handle(type, payload, buf, len - 1)
            }
        } catch (e: Exception) {
            Log.i(TAG, "client closed: $e")
        } finally {
            runCatching { s.close() }
            if (client === s) {
                client = null
                out = null
                MeterModel.connected = false
            }
        }
    }

    private fun handle(type: Int, p: ByteBuffer, raw: ByteArray, payloadLen: Int) {
        when (type) {
            HELLO -> {
                val o = JSONObject(String(raw, 1, payloadLen, Charsets.UTF_8))
                MeterModel.sampleRate = o.optDouble("sampleRate", 48000.0)
                MeterModel.channels = o.optInt("channels", 2)
                val arr = o.optJSONArray("presets")
                if (arr != null) {
                    MeterModel.presets = (0 until arr.length()).map { k ->
                        val j = arr.getJSONObject(k)
                        Preset(
                            j.getString("name"),
                            j.getDouble("loudnessTarget").toFloat(),
                            j.getDouble("tolerance").toFloat(),
                            j.getString("gate"),
                            j.getDouble("peakTarget").toFloat(),
                            j.getDouble("lraMin").toFloat(),
                            j.getDouble("lraMax").toFloat(),
                            j.optString("unit", "LUFS"),
                            j.optString("notes", ""),
                        )
                    }
                }
            }
            STATE -> {
                val o = JSONObject(String(raw, 1, payloadLen, Charsets.UTF_8))
                MeterModel.state = PluginState.fromJson(o, MeterModel.state)
            }
            HISTORY_RESET -> MeterModel.history.clear()
            LEVELS -> {
                val n = minOf(p.get().toInt() and 0xFF, lvPeak.size)
                for (c in 0 until n) {
                    lvPeak[c] = p.float
                    lvRms[c] = p.float
                }
                MeterModel.pushLevels(lvPeak, lvRms, n)
            }
            LOUDNESS -> {
                val m = p.float; val st = p.float; val i = p.float; val mMax = p.float
                val lra = p.float; val lo = p.float; val hi = p.float; val tp = p.float
                val elapsed = p.double
                val flags = p.get().toInt()
                val first = p.int
                val count = p.short.toInt() and 0xFFFF
                val pts = FloatArray(count * 3)
                for (k in pts.indices) pts[k] = p.float
                MeterModel.history.append(first, pts, count)
                MeterModel.loudness = LoudnessFrame(m, st, i, mMax, lra, lo, hi, tp, elapsed,
                    paused = (flags and 1) != 0, frozen = (flags and 2) != 0)
                MeterModel.loudnessSeq++
            }
            SPECTRUM -> {
                val f = MeterModel.spareSpectrum()
                f.type = p.get().toInt() and 0xFF
                val n = p.short.toInt() and 0xFFFF
                f.ensure(n)
                f.fMin = p.float; f.fMax = p.float
                if (f.type != 0) for (k in 0 until n) f.centers[k] = p.float
                for (k in 0 until n) f.db[k] = p.short / 100f
                MeterModel.publishSpectrum(f)
            }
            SPECTROGRAM -> {
                val n = p.short.toInt() and 0xFFFF
                MeterModel.spectrogram.fMin = p.float
                MeterModel.spectrogram.fMax = p.float
                MeterModel.spectrogram.add(p, n)
            }
            SOUND_FIELD -> {
                val corr = p.float; val bal = p.float
                val n = p.short.toInt() and 0xFFFF
                if (lrBuf.size < n * 2) lrBuf = FloatArray(n * 2)
                for (k in 0 until n * 2) lrBuf[k] = p.short / 16384f
                val bins = p.get().toInt() and 0xFF
                val polar = MeterModel.soundField.polar
                for (k in 0 until bins) { val v = (p.short.toInt() and 0xFFFF) / 16384f; if (k < polar.size) polar[k] = v }
                MeterModel.soundField.push(lrBuf, n, corr, bal)
            }
            LAYOUT -> {
                MeterModel.layoutsJson = String(raw, 1, payloadLen, Charsets.UTF_8)
                MeterModel.layoutsSeq++
            }
            SCOPE -> MeterModel.scope.readFrame(p)
            BAND_POINTS -> MeterModel.scope.readBandPoints(p)
            THEMES -> {
                MeterModel.themesJson = String(raw, 1, payloadLen, Charsets.UTF_8)
                MeterModel.themesSeq++
            }
        }
    }

    // ---------------------------------------------------------------- R9 → PC
    /** 설정 일부 변경. 예: {"preset":3} / {"loudnessTarget":-20} / {"gate":"off"} */
    fun sendState(partial: JSONObject) {
        // 화면이 바로 반응하도록 로컬에도 먼저 반영 (플러그인이 STATE로 확정해서 다시 보냄)
        MeterModel.state = PluginState.fromJson(partial, MeterModel.state)
        send(SET_STATE, partial.toString())
    }

    fun sendCommand(cmd: String) = send(COMMAND, JSONObject().put("cmd", cmd).toString())
    fun sendCommand(o: JSONObject) = send(COMMAND, o.toString())

    private fun send(type: Int, json: String) {
        val o = out ?: return
        sender.execute {
            try {
                val body = json.toByteArray(Charsets.UTF_8)
                val header = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
                header.putInt(body.size + 1).put(type.toByte())
                synchronized(o) {
                    o.write(header.array())
                    o.write(body)
                    o.flush()
                }
            } catch (e: Exception) {
                Log.w(TAG, "send failed: $e")
            }
        }
    }
}
