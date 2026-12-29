package labs.magi.mobilemcp

import org.junit.Assert.assertEquals
import org.junit.Test

class IslandPositionTest {
    // Horizontal centring is WindowManager's job (CENTER_HORIZONTAL gravity,
    // params.x = calibration offset only, default 0); only the vertical
    // origin is computed here.
    @Test fun centresPillOnStatusBarRow() {
        assertEquals(5, IslandPosition.windowY(centreY = 55, pillCentreInWindowY = 50, offsetYPx = 0))
    }

    @Test fun calibrationOffsetShiftsVertically() {
        assertEquals(-12, IslandPosition.windowY(centreY = 55, pillCentreInWindowY = 50, offsetYPx = -17))
    }

    @Test fun defaultHeightFollowsStatusBar() {
        assertEquals(24, IslandPosition.defaultHeightDp(28))
        assertEquals(27, IslandPosition.defaultHeightDp(32))
        assertEquals(22, IslandPosition.defaultHeightDp(20))
        assertEquals(32, IslandPosition.defaultHeightDp(48))
    }

    @Test fun ownerTunedDefaults() {
        assertEquals(30, IslandPosition.DEFAULT_HEIGHT_DP)
        assertEquals(6, IslandPosition.DEFAULT_OFFSET_Y_DP)
        assertEquals(240, IslandPosition.PILL_WIDTH_DP)
    }

    @Test fun neverHangsBelowStatusBarWhenPillTaller() {
        // Short status bar (centre y=35) with a tall pill centre at 50:
        // origin goes slightly negative instead of pushing the pill down.
        assertEquals(-15, IslandPosition.windowY(centreY = 35, pillCentreInWindowY = 50, offsetYPx = 0))
    }
}
