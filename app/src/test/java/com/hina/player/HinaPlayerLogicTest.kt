package com.hina.player

import com.hina.player.files.VideoFileScanner
import com.hina.player.player.PlayerGestureController
import com.hina.player.subtitle.SubtitleUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HinaPlayerLogicTest {

    @Test
    fun slideSeek_ignoresTouchesStartingInEdgeGuardZones() {
        val width = 2400f
        val height = 1080f
        val edgeGuard = 144f // ~48dp at 3x density
        val verticalGuard = 60f

        // Left & right swipe-back edges must be ignored
        assertTrue(
            PlayerGestureController.isStartInEdgeGuardZone(
                downX = 30f, downY = 540f,
                viewWidth = width, viewHeight = height,
                leftGuardPx = edgeGuard, rightGuardPx = edgeGuard, verticalGuardPx = verticalGuard,
            )
        )
        assertTrue(
            PlayerGestureController.isStartInEdgeGuardZone(
                downX = width - 50f, downY = 540f,
                viewWidth = width, viewHeight = height,
                leftGuardPx = edgeGuard, rightGuardPx = edgeGuard, verticalGuardPx = verticalGuard,
            )
        )

        // Top & bottom system bar edges must be ignored
        assertTrue(
            PlayerGestureController.isStartInEdgeGuardZone(
                downX = 1200f, downY = 20f,
                viewWidth = width, viewHeight = height,
                leftGuardPx = edgeGuard, rightGuardPx = edgeGuard, verticalGuardPx = verticalGuard,
            )
        )

        // Interior touch should allow horizontal slide seek
        assertFalse(
            PlayerGestureController.isStartInEdgeGuardZone(
                downX = 1200f, downY = 540f,
                viewWidth = width, viewHeight = height,
                leftGuardPx = edgeGuard, rightGuardPx = edgeGuard, verticalGuardPx = verticalGuard,
            )
        )
    }

    @Test
    fun slideSeek_ignoresMovementWithinDeadZone() {
        val deadZone = 100f
        val width = 2000f
        assertEquals(0L, PlayerGestureController.calculateSeekDeltaMs(0f, deadZone, width))
        assertEquals(0L, PlayerGestureController.calculateSeekDeltaMs(50f, deadZone, width))
        assertEquals(0L, PlayerGestureController.calculateSeekDeltaMs(-100f, deadZone, width))
    }

    @Test
    fun slideSeek_halfScreenSlideMovesTwoMinutes() {
        val deadZone = 100f
        val width = 2000f
        // Center to edge = width / 2 = 1000px -> moves exactly 2 minutes (120,000 ms)
        assertEquals(
            120_000L,
            PlayerGestureController.calculateSeekDeltaMs(1000f, deadZone, width),
        )
        assertEquals(
            -120_000L,
            PlayerGestureController.calculateSeekDeltaMs(-1000f, deadZone, width),
        )
    }

    @Test
    fun smiToWebVtt_convertsKoreanCaptionsCleanly() {
        val smi = """
            <SAMI>
            <BODY>
            <SYNC Start=1000><P Class=KRCC>안녕하세요<br>히나 플레이어입니다
            <SYNC Start=3500><P Class=KRCC>&nbsp;
            <SYNC Start=5000><P Class=KRCC>두 번째 자막
            </BODY>
            </SAMI>
        """.trimIndent()

        val vtt = SubtitleUtils.convertSmiToWebVtt(smi)
        assertTrue(vtt.startsWith("WEBVTT"))
        assertTrue(vtt.contains("00:00:01.000 --> 00:00:03.500"))
        assertTrue(vtt.contains("안녕하세요\n히나 플레이어입니다"))
        assertTrue(vtt.contains("00:00:05.000 --> 00:00:09.000"))
        assertTrue(vtt.contains("두 번째 자막"))
    }

    @Test
    fun naturalSort_ordersNumbersNaturally() {
        val files = listOf(
            File("ep10.mp4"),
            File("ep2.mp4"),
            File("ep1.mp4"),
            File("ep20.mp4"),
        ).sortedWith(VideoFileScanner.NaturalFileComparator)

        assertEquals(
            listOf("ep1.mp4", "ep2.mp4", "ep10.mp4", "ep20.mp4"),
            files.map { it.name },
        )
    }

    @Test
    fun formatDuration_handlesMinutesAndHours() {
        assertEquals("00:00", VideoFileScanner.formatDuration(0L))
        assertEquals("02:05", VideoFileScanner.formatDuration(125_000L))
        assertEquals("1:05:09", VideoFileScanner.formatDuration(3_909_000L))
        assertEquals("+02:00", VideoFileScanner.formatSignedDelta(120_000L))
        assertEquals("-00:10", VideoFileScanner.formatSignedDelta(-10_000L))
    }
}
