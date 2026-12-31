package com.applephotos.android.ui.components

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FormatUtils {
    private val monthHeaderFmt = SimpleDateFormat("yyyy년 M월", Locale.KOREA)
    private val fullDateTimeFmt = SimpleDateFormat("yyyy년 M월 d일 (E) a h:mm", Locale.KOREA)
    private val shortTimeFmt = SimpleDateFormat("a h:mm", Locale.KOREA)

    fun formatMonthYear(epochMs: Long): String =
        if (epochMs <= 0L) "" else monthHeaderFmt.format(Date(epochMs))

    fun formatFullDateTime(epochMs: Long): String =
        if (epochMs <= 0L) "" else fullDateTimeFmt.format(Date(epochMs))

    fun formatRelativeTime(epochMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (epochMs <= 0L) return "기록 없음"
        val diffSec = ((nowMs - epochMs) / 1000L).coerceAtLeast(0L)
        return when {
            diffSec < 10 -> "방금 전"
            diffSec < 60 -> "${diffSec}초 전"
            diffSec < 3600 -> "${diffSec / 60}분 전"
            diffSec < 86_400 -> "${diffSec / 3600}시간 전 (${shortTimeFmt.format(Date(epochMs))})"
            else -> fullDateTimeFmt.format(Date(epochMs))
        }
    }

    fun formatDuration(durationMs: Long): String {
        val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%d:%02d", mins, secs)
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            else -> String.format(Locale.US, "%.0f KB", bytes / kb)
        }
    }
}
