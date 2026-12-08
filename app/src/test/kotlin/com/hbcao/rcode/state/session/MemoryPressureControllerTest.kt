package com.hbcao.rcode.state.session

import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.FakeEditorSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 200 MiB / 180 MiB hysteresis of the memory soft hint (T-0037 V7, ADR-0005 §6).
 */
class MemoryPressureControllerTest {
    private class Factory : EditorSessionFactory {
        override fun create(): EditorSessionApi = FakeEditorSession()
    }

    private val mib = 1024L * 1024L

    @Test
    fun `the hint appears at 200 MiB and resets below 180 MiB`() {
        val host = DocumentSessionHost(Factory())
        var size = 199L * mib
        val controller = MemoryPressureController({ host.allSessions() }, byteLength = { size })

        assertFalse(controller.check())
        assertEquals(size, controller.lastTotalBytes)

        size = 200L * mib
        assertTrue("exactly 200 MiB triggers the hint", controller.check())

        // Hysteresis: staying between the two bounds keeps the hint, it does not flicker.
        size = 199L * mib
        assertTrue(controller.check())
        size = 181L * mib
        assertTrue(controller.check())
        size = 180L * mib
        assertTrue(controller.check())

        size = 179L * mib
        assertFalse(controller.check())
        assertFalse(controller.pressure.value)
    }

    @Test
    fun `the total sums every tab`() {
        val host = DocumentSessionHost(Factory())
        host.appendOpenedTab(
            FakeEditorSession(),
            com.hbcao.rcode.platform.document
                .DocumentKey("content://b"),
            "b",
            "content://b",
            true,
            null,
            2,
            com.hbcao.rcode.editor.DocumentFormat.NEW_FILE,
        )
        val sizes = mapOf(1L to 100L * mib, 2L to 101L * mib)
        val controller =
            MemoryPressureController(
                { host.allSessions() },
                byteLength = { tab -> sizes.getValue(tab.tabId) },
            )

        assertTrue(controller.check())
        assertEquals(201L * mib, controller.lastTotalBytes)
    }

    @Test
    fun `the hint fires once until it resets`() {
        val host = DocumentSessionHost(Factory())
        var size = 250L * mib
        val controller = MemoryPressureController({ host.allSessions() }, byteLength = { size })
        val events = mutableListOf<Boolean>()

        events += controller.check()
        size = 260L * mib
        events += controller.check()
        size = 150L * mib
        events += controller.check()
        size = 210L * mib
        events += controller.check()

        assertEquals(listOf(true, true, false, true), events)
    }
}
