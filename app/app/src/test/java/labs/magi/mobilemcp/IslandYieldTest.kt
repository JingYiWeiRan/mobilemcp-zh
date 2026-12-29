package labs.magi.mobilemcp

import android.app.Notification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IslandYieldTest {
    @Test fun otpYields() = assertTrue(IslandYield.shouldYield(null, false, true))
    @Test fun callYields() =
        assertTrue(IslandYield.shouldYield(Notification.CATEGORY_CALL, false, false))
    @Test fun fullScreenYields() = assertTrue(IslandYield.shouldYield(null, true, false))
    @Test fun ordinaryDoesNotYield() =
        assertFalse(IslandYield.shouldYield(Notification.CATEGORY_MESSAGE, false, false))
    @Test fun yieldWindowIsEightSeconds() {
        assertEquals(8_000L, IslandYield.YIELD_MS)
        assertTrue(IslandYield.isSuppressed(1_000L, 9_000L))
        assertFalse(IslandYield.isSuppressed(9_000L, 9_000L))
    }
}
