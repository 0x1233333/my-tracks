package app.fogtrace.core.fog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class FogTileTest {

    @Test
    fun setCellAndBinaryRoundTrip() {
        val tile = FogTile(tx = 428, ty = 208)
        assertTrue(tile.setCell(100, 200))
        assertFalse(tile.setCell(100, 200)) // idempotent
        assertTrue(tile.setCell(101, 200))
        assertEquals(2, tile.exploredCells)
        assertTrue(tile.isCellExplored(100, 200))
        assertFalse(tile.isCellExplored(102, 200))
        assertTrue(tile.hasAnyInRect(96, 192, 128, 224))
        assertFalse(tile.hasAnyInRect(0, 0, 64, 64))

        val baos = ByteArrayOutputStream()
        tile.writeTo(baos)
        val restored = FogTile.readFrom(ByteArrayInputStream(baos.toByteArray()))!!
        assertEquals(428, restored.tx)
        assertEquals(208, restored.ty)
        assertEquals(2, restored.exploredCells)
        assertTrue(restored.isCellExplored(100, 200))
        assertTrue(restored.isCellExplored(101, 200))
        assertFalse(restored.isCellExplored(102, 200))
    }
}
