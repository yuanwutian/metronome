package com.example.metronome

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * 节拍音频引擎。
 *
 * 核心思路：不用 Handler.postDelayed / 协程 delay 来"定时"，而是让 AudioTrack
 * 以固定块持续写入静音或点击声，节拍点由**采样的绝对位置**推导。
 * 这样时间基准就是声卡时钟，运行一小时也不会累积漂移。
 */
class MetronomeEngine {

    companion object {
        private const val SAMPLE_RATE = 48_000
        private const val BLOCK = 256          // 每次写入 256 帧 ≈ 5.3 ms
        private const val BUFFER_BYTES = 8192  // 8192 字节 = 2048 帧 ≈ 43ms 的环形缓冲
        private const val CLICK_MS = 35        // 点击音长度
        private const val AMP_ACCENT = 0.85f   // 第一拍
        private const val AMP_SECONDARY = 0.68f // 次强拍（6/8 的第 4 个八分音符）
        private const val AMP_NORMAL = 0.50f   // 其余拍
    }

    @Volatile
    var bpm: Int = 120
        set(value) {
            field = value.coerceIn(30, 250)
        }

    @Volatile
    var beatsPerBar: Int = 4
        set(value) {
            val v = value.coerceIn(1, 12)
            if (v != field) {
                field = v
                barDirty = true      // 换拍号后，下一拍强制回到首拍
            }
        }

    /**
     * 次强拍的位置（0 基，-1 表示没有次强拍）。
     * 例如 6/8 的两个重音在 1 和 4，这里就是 3。
     */
    @Volatile
    var secondaryBeat: Int = -1
        set(value) {
            val v = value.coerceIn(-1, 11)
            if (v != field) {
                field = v
                barDirty = true
            }
        }

    /** 每拍回调，在主线程执行；参数是拍序号，0 = 第一拍（重音）。 */
    @Volatile
    var onBeat: ((Int) -> Unit)? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private var track: AudioTrack? = null
    private var worker: Thread? = null

    /** 每次 start/stop 递增；已排队的 UI 回调靠它判断是否过期。 */
    @Volatile
    private var generation = 0L

    @Volatile
    private var running = false

    /** 写进缓冲到真正出声的实测延迟（毫秒），用于让界面高亮与声音对齐。 */
    @Volatile
    private var outputLatencyMs: Long = 0

    /** 拍号变更标记，由音频线程在下一拍消费。 */
    @Volatile
    private var barDirty = false

    val isRunning: Boolean get() = running

    @Synchronized
    fun start() {
        if (running) return
        generation++
        running = true
        worker = Thread(::renderLoop, "metronome-audio").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    @Synchronized
    fun stop() {
        generation++
        running = false
        val w = worker
        // 不能等自己（理论上不会发生，防御一下）
        if (w != null && w !== Thread.currentThread()) {
            try {
                w.join(800)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        worker = null
        releaseTrack()
    }

    private fun releaseTrack() {
        val t = track ?: return
        track = null
        closeTrack(t)
    }

    /** 关闭并释放一条具体的 Track，重复调用安全。 */
    private fun closeTrack(t: AudioTrack) {
        try {
            if (t.playState != AudioTrack.PLAYSTATE_STOPPED) {
                t.pause()
                t.flush()
                t.stop()
            }
        } catch (_: Exception) {
            // 已释放或从未启动，忽略
        }
        try {
            t.release()
        } catch (_: Exception) {
            // 重复释放，忽略
        }
    }

    private fun renderLoop() {
        val accentWave = clickWave(2000.0, AMP_ACCENT)
        val secondaryWave = clickWave(1500.0, AMP_SECONDARY)
        val normalWave = clickWave(1200.0, AMP_NORMAL)

        // 建轨失败必须把 running 复位，否则 start() 会一直被 `if (running) return` 拦住
        val t = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(BUFFER_BYTES)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
        } catch (e: Exception) {
            Log.e("MetronomeEngine", "AudioTrack 创建失败", e)
            running = false
            return
        }

        track = t

        val block = FloatArray(BLOCK)
        var samplesToBeat = 0.0    // 距离下一拍还剩多少采样；0 表示立刻响
        var beatIndex = 0
        var wave: FloatArray? = null
        var wavePos = 0
        var writtenTotal = 0L
        var lastCalibMs = SystemClock.elapsedRealtime() - 700   // 首帧后 ~300ms 先标定一次

        try {
            t.play()

            while (running) {
                // 每个块重新取一次 bpm，改速度可以立刻生效
                val samplesPerBeat = SAMPLE_RATE * 60.0 / bpm

                for (i in 0 until BLOCK) {
                    if (samplesToBeat <= 0.0) {
                        if (barDirty) {
                            beatIndex = 0
                            barDirty = false
                        }
                        wave = when (beatIndex) {
                            0 -> accentWave
                            secondaryBeat -> secondaryWave
                            else -> normalWave
                        }
                        wavePos = 0
                        emitBeat(beatIndex)
                        beatIndex = (beatIndex + 1) % beatsPerBar
                        samplesToBeat += samplesPerBeat
                    }
                    var v = 0f
                    val w = wave
                    if (w != null && wavePos < w.size) {
                        v = w[wavePos]
                        wavePos++
                    }
                    block[i] = v
                    samplesToBeat -= 1.0
                }

                // WRITE_BLOCKING：缓冲区满时自然阻塞，时间基准交给声卡。
                // 返回帧数可能小于 BLOCK（被 stop/pause 打断时），必须补写完，
                // 否则丢掉的尾部采样会让声音时间轴提前 → 漏拍、错拍。
                var offset = 0
                var stalls = 0
                while (offset < BLOCK && running) {
                    val n = t.write(block, offset, BLOCK - offset, AudioTrack.WRITE_BLOCKING)
                    if (n < 0) {
                        offset = -1
                        break
                    }
                    if (n == 0) {
                        if (++stalls > 100) {   // 连续写不进去说明 Track 已经废了
                            offset = -1
                            break
                        }
                        Thread.yield()
                        continue
                    }
                    stalls = 0
                    offset += n
                }
                if (offset < 0) break

                // 每秒标定一次「写进缓冲 → 真正出声」的延迟
                writtenTotal += offset
                val nowMs = SystemClock.elapsedRealtime()
                if (nowMs - lastCalibMs >= 1000) {
                    lastCalibMs = nowMs
                    val head = try { t.playbackHeadPosition.toLong() } catch (_: Exception) { -1L }
                    val ts = AudioTimestamp()
                    val tsOk = try { t.getTimestamp(ts) } catch (_: Exception) { false }
                    val headLat = if (head >= 0) (writtenTotal - head) * 1000 / SAMPLE_RATE else -1

                    // 时间戳可能是无效值（nanoTime=0、framePosition 回绕），
                    // 直接用会算出巨大的延迟并被 clamp 到 600ms，高亮一路滞后
                    val queued = writtenTotal - ts.framePosition
                    val tsValid = tsOk &&
                        ts.nanoTime > 0L &&
                        ts.framePosition >= 0L &&
                        queued in 0L..(SAMPLE_RATE * 2L)
                    val tsLat = if (tsValid) {
                        (System.nanoTime() - ts.nanoTime) / 1_000_000L +
                            queued * 1000 / SAMPLE_RATE
                    } else -1L

                    outputLatencyMs =
                        (if (tsLat >= 0) tsLat else headLat.coerceAtLeast(0)).coerceIn(0, 600)
                }
            }
        } catch (e: Exception) {
            // 与 stop() 并发时 Track 可能已经失效。异常绝不能逃出这个线程，
            // 后台线程未捕获异常会直接被系统当成崩溃处理，整个 App 挂掉。
            Log.w("MetronomeEngine", "渲染线程退出: ${e.message}")
        } finally {
            running = false
            // 只释放自己这条 Track：如果 stop() 已经 timeout 返回、
            // 而新的一轮 start() 又建了新的 Track，这里不能把它误杀
            if (track === t) {
                track = null
                closeTrack(t)
            }
        }
    }

    private fun emitBeat(index: Int) {
        val callback = onBeat ?: return
        // 延迟 = 写进缓冲到真正出声的时间，让界面高亮与听到的声音对齐
        val g = generation
        mainHandler.postDelayed({
            // 已经 stop() 或重新 start() 过，这条回调过期了。
            // 不校验的话，按下停止后约 1/4 秒拍点还会自己亮一下。
            if (running && g == generation) callback(index)
        }, outputLatencyMs)
    }

    /** 生成一个带指数衰减包络的正弦点击音。 */
    private fun clickWave(freq: Double, amp: Float): FloatArray {
        val n = SAMPLE_RATE * CLICK_MS / 1000
        return FloatArray(n) { i ->
            val t = i.toDouble() / SAMPLE_RATE
            val envelope = exp(-t * 150.0)          // 约 20 ms 内衰减到接近 0
            (sin(2.0 * PI * freq * t) * envelope * amp).toFloat()
        }
    }
}
