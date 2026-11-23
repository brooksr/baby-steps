package com.babysteps.nurserysensor.care.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class NurseryCameraTest {
    @Test fun picksTheChannelForTheChosenQuality() {
        val main="rtsp://u:p@192.168.254.167:554/ch0"
        assertEquals("rtsp://u:p@192.168.254.167:554/ch1",NurseryCamera.streamUrl(main,hd=false))
        assertEquals(main,NurseryCamera.streamUrl(main,hd=true))
        assertEquals(main,NurseryCamera.streamUrl("rtsp://u:p@192.168.254.167:554/ch1",hd=true))
    }

    @Test fun leavesAnotherPathAlone() {
        assertEquals("rtsp://cam/live",NurseryCamera.streamUrl("rtsp://cam/live",hd=false))
    }

    @Test fun ignoresMedia3sUnknownBuffer() {
        assertEquals(1200L,sensibleBufferMs(1200))
        assertEquals(null,sensibleBufferMs(9_223_372_036_661_000))   // shown as "9223372036661 s behind live"
        assertEquals(null,sensibleBufferMs(-5))
    }
}
