package labs.magi.mobilemcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CutoutLayoutTest {
    // Screen 1260px, pill 1108px centred -> pill left edge at 76px.
    @Test fun centredCutoutSplitsSegments() {
        val seg = CutoutLayout.segments(
            screenWidthPx = 1260, pillWidthPx = 1108,
            cutoutLeftPx = 580, cutoutRightPx = 680,
            marginPx = 28, badgeEndPx = 110,
        )
        assertEquals(580 - 76 - 28, seg.leftLimit)
        assertEquals(680 - 76 + 28, seg.rightStart)
        assertTrue(seg.badgeFitsLeft)
    }

    @Test fun offCentreCutoutStillAvoided() {
        // Punch hole left of centre: right segment starts after the hole,
        // badge still fits on the left.
        val seg = CutoutLayout.segments(
            screenWidthPx = 1260, pillWidthPx = 1108,
            cutoutLeftPx = 300, cutoutRightPx = 400,
            marginPx = 28, badgeEndPx = 110,
        )
        assertEquals(400 - 76 + 28, seg.rightStart)
        assertTrue(seg.badgeFitsLeft)
    }

    @Test fun narrowPillStillSplitsAroundCutout() {
        // v0.6.18 width 240dp on 1260px/3.5 density screen = 840px pill,
        // left edge 210px; centred hole 580..680.
        val seg = CutoutLayout.segments(
            screenWidthPx = 1260, pillWidthPx = 840,
            cutoutLeftPx = 580, cutoutRightPx = 680,
            marginPx = 28, badgeEndPx = 119,
        )
        assertEquals(580 - 210 - 28, seg.leftLimit)
        assertEquals(680 - 210 + 28, seg.rightStart)
        assertTrue(seg.badgeFitsLeft)
        // Label room right of the hole: 840 - 498 - margins > 300px.
        assertTrue(840 - seg.rightStart > 300)
    }

    @Test fun holeTooFarLeftBadgeMovesRight() {
        val seg = CutoutLayout.segments(
            screenWidthPx = 1260, pillWidthPx = 1108,
            cutoutLeftPx = 120, cutoutRightPx = 220,
            marginPx = 28, badgeEndPx = 110,
        )
        assertFalse(seg.badgeFitsLeft)
    }
}

class IslandLayoutTest {
    // Native proportions: pill 45% of 1260 = 567px, centred on cutout 580..680.
    private fun plan(text:Int, cutL:Int?=580, cutR:Int?=680) = IslandLayout.plan(1260,cutL,cutR,0,77,text,24,35,420,840)
    @org.junit.Test fun nativeWidthIconLeftTextRight() {
        val p = plan(180)
        org.junit.Assert.assertEquals(567, p.pillWidthPx)
        org.junit.Assert.assertEquals(630-567/2, p.pillLeftPx)
        org.junit.Assert.assertEquals(17, p.badgeStartPx) // icon at left end
        org.junit.Assert.assertEquals(p.pillWidthPx-35, p.labelStartPx+p.labelWidthPx) // text at right end
        // cutout inside pill middle black zone, no overlap with icon/text
        org.junit.Assert.assertTrue(p.pillLeftPx+p.badgeStartPx+77 < 580)
        org.junit.Assert.assertTrue(p.pillLeftPx+p.labelStartPx > 680)
    }
    @org.junit.Test fun shortIntentTruncated() {
        org.junit.Assert.assertEquals("打开支付宝", IslandLayout.shortIntent("打开支付宝"))
        org.junit.Assert.assertEquals("点击我的积分明细页面", IslandLayout.shortIntent("点击我的积分明细页面"))
    }
    @org.junit.Test fun noCutoutCentred() {
        val p = plan(200,null,null)
        org.junit.Assert.assertEquals(630-567/2, p.pillLeftPx)
    }
}
