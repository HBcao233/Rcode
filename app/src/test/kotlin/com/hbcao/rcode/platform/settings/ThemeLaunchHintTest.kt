package com.hbcao.rcode.platform.settings

import com.hbcao.rcode.state.ThemeMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * T-0050: the synchronous theme hint that removes the light-to-dark cold-start flash.
 *
 * The hint is a hint, not a source of truth: a missing, unreadable or corrupt file must
 * degrade to `SYSTEM` instead of crashing the launch.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ThemeLaunchHintTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `a missing file falls back to the system mode`() {
        val hint = ThemeLaunchHint(File(temporaryFolder.root, "absent.txt"))
        assertEquals(ThemeMode.DEFAULT, hint.read())
        assertEquals(ThemeMode.SYSTEM, hint.read())
    }

    @Test
    fun `a written mode is read back`() =
        runTest {
            val file = File(temporaryFolder.root, "nested/theme_mode.txt")
            val hint = ThemeLaunchHint(file, ioDispatcher = UnconfinedTestDispatcher(testScheduler))

            hint.write(ThemeMode.DARK)
            assertEquals(ThemeMode.DARK, hint.read())

            hint.write(ThemeMode.LIGHT)
            assertEquals(ThemeMode.LIGHT, hint.read())

            // No temporary file is left behind by the atomic write.
            assertTrue(
                file.parentFile
                    ?.listFiles()
                    .orEmpty()
                    .none { it.name.endsWith(".tmp") },
            )
        }

    @Test
    fun `a corrupt or unknown value falls back to the system mode`() {
        val file = File(temporaryFolder.root, "theme_mode.txt")
        file.writeText("sepia")

        assertEquals(ThemeMode.SYSTEM, ThemeLaunchHint(file).read())
    }
}
