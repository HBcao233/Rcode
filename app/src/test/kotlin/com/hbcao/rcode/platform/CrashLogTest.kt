package com.hbcao.rcode.platform

import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the crash report layout used when there is no adb (T-0031 debug aid). */
class CrashLogTest {
    @Test
    fun `report carries the thread, device and stack trace`() {
        val error = IllegalStateException("boom", RuntimeException("cause"))

        val report =
            CrashLog.format(
                threadName = "main",
                error = error,
                timestamp = "2026-06-12 10:00:00.000 +0800",
                device = "Google Pixel, Android 7.0 (SDK 24)",
            )

        assertTrue(report.contains("time: 2026-06-12 10:00:00.000 +0800"))
        assertTrue(report.contains("thread: main"))
        assertTrue(report.contains("device: Google Pixel, Android 7.0 (SDK 24)"))
        assertTrue(report.contains("java.lang.IllegalStateException: boom"))
        assertTrue(report.contains("Caused by: java.lang.RuntimeException: cause"))
        assertTrue(report.contains("CrashLogTest"))
    }
}
