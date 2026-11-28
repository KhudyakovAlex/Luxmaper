package com.luxmaper.app.link

import com.luxmaper.app.model.Point2D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LuxLinkTest {

    @Test
    fun encode_oneDecimal() {
        assertEquals("12.3", LuxLink.encode(12.34f))
    }

    @Test
    fun decode_numberNoneAndGarbage() {
        assertEquals(10.5f, LuxLink.decode("10.5")!!, 0.01f)
        assertEquals(12f, LuxLink.decode(" 12.0 ")!!, 0.01f)
        assertNull(LuxLink.decode(LuxLink.NONE))
        assertNull(LuxLink.decode(""))
        assertNull(LuxLink.decode("нет"))
        assertNull(LuxLink.decode("-1"))
    }

    @Test
    fun shouldPlacePoint_respectsHalfMeter() {
        val origin = Point2D(1f, 1f)
        assertTrue(LuxLink.shouldPlacePoint(null, origin))
        assertFalse(LuxLink.shouldPlacePoint(origin, Point2D(1.4f, 1f)))
        assertTrue(LuxLink.shouldPlacePoint(origin, Point2D(1.5f, 1f)))
    }
}
