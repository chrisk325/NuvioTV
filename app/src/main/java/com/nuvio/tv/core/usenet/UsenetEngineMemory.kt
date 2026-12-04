package com.nuvio.tv.core.usenet

import android.app.ActivityManager
import android.content.Context

/**
 * The memory target handed to the Usenet engine. The engine sizes its read-ahead window from it
 * (two articles per provider connection, roughly 2 MiB of budget each, less 48 MiB of headroom),
 * so the former 144 MiB held any account above about 30 connections to a fraction of its
 * bandwidth. Low-RAM devices and those under [LARGE_BUDGET_MIN_DEVICE_MB] keep the former,
 * smaller targets.
 */
internal object UsenetEngineMemory {
    const val LARGE_BUDGET_MIN_DEVICE_MB = 3 * 1024
    const val LARGEST_BUDGET_MIN_DEVICE_MB = 4 * 1024

    fun memoryMiB(profile: String, deviceMemoryMb: Int): Int {
        if (deviceMemoryMb < LARGE_BUDGET_MIN_DEVICE_MB) {
            return when (profile) {
                "low-memory" -> 96
                "throughput" -> 224
                else -> 144
            }
        }
        return when (profile) {
            "low-memory" -> 128
            "throughput" -> if (deviceMemoryMb >= LARGEST_BUDGET_MIN_DEVICE_MB) 512 else 320
            else -> 320
        }
    }

    /** The device's total RAM in MiB; 0, which keeps the smaller targets, when unknown or low-RAM. */
    fun deviceMemoryMb(context: Context): Int {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0
        if (manager.isLowRamDevice) return 0
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        return (info.totalMem / (1024L * 1024L)).toInt()
    }
}
