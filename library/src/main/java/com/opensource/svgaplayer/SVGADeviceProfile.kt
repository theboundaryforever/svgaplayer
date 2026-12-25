package com.opensource.svgaplayer

import android.app.ActivityManager
import android.content.Context
import android.os.Build

/**
 * 按设备能力给出加载和播放档位。解码尺寸和常驻内存所有机型一致（内存优先）；低端机另外收紧缓存、并发和播放帧率。
 */
internal object SVGADeviceProfile {
    private const val MAX_SIDE = 720
    private const val RESIDENT_BYTES = 24 * 1024 * 1024
    private const val LOW_RAM_CACHE_BYTES = 6 * 1024 * 1024
    private const val LOW_END_CACHE_BYTES = 12 * 1024 * 1024
    private const val NORMAL_CACHE_BYTES = 16 * 1024 * 1024
    private const val LOW_END_PLAY_FPS = 15
    private const val LOW_END_TOTAL_MEM = 3L * 1024 * 1024 * 1024
    private const val LOW_END_MEMORY_CLASS = 128

    @Volatile
    private var installed = false

    @Volatile
    var lowEnd: Boolean = false
        private set

    @Volatile
    private var lowRam = false

    val maxDecodeSide: Int
        get() = MAX_SIDE

    val maxResidentBytes: Int
        get() = RESIDENT_BYTES

    val memoryCacheBytes: Int
        get() = when {
            lowRam -> LOW_RAM_CACHE_BYTES
            lowEnd -> LOW_END_CACHE_BYTES
            else -> NORMAL_CACHE_BYTES
        }

    val decodeConcurrency: Int
        get() = if (lowEnd) 1 else 2

    fun install(context: Context?) {
        val app = context?.applicationContext ?: return
        if (installed) return
        synchronized(this) {
            if (installed) return
            lowRam = detectLowRam(app)
            lowEnd = lowRam || detectLowEnd(app)
            installed = true
        }
    }

    /**
     * 低端机把高于 15fps 的动画按整数步长抽帧。播放时长仍按原始 FPS 计算。
     */
    fun frameStep(sourceFps: Int): Int {
        if (!lowEnd) return 1
        val fps = sourceFps.coerceAtLeast(1)
        if (fps <= LOW_END_PLAY_FPS) return 1
        var step = 1
        while (fps / (step + 1) >= LOW_END_PLAY_FPS) {
            step++
        }
        return step
    }

    private fun detectLowRam(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT) return false
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        return manager?.isLowRamDevice == true
    }

    private fun detectLowEnd(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return true
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return false
        if (manager.memoryClass in 1..LOW_END_MEMORY_CLASS) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
            val info = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(info)
            if (info.totalMem in 1..LOW_END_TOTAL_MEM) return true
        }
        val cores = Runtime.getRuntime().availableProcessors()
        return cores in 1..4 && manager.memoryClass in 1..192
    }
}
