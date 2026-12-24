package dev.dashcam.poc

import android.os.BadParcelableException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ForeignExtrasTest {
    @Test
    fun extrasOfAnUnknownClassAreLikeNone() {
        assertNull(readForeign<String> { throw BadParcelableException("ClassNotFoundException when unmarshalling") })
        assertEquals("link", readForeign { "link" })
    }
}
