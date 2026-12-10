package takagi.ru.monica.ime

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class ImeKeyHeightTest {
    @Test fun fullHeightSplitsAvailableSpaceIntoFourRowsWithGaps() {
        assertEquals(48.dp, imeKeyHeight(216.dp))
        assertEquals(33.dp, imeKeyHeight(156.dp))
    }

    @Test fun constrainedHeightNeverProducesNegativeKeyHeight() {
        assertEquals(0.dp, imeKeyHeight(24.dp))
        assertEquals(0.dp, imeKeyHeight(16.dp))
        assertEquals(0.dp, imeKeyHeight(0.dp))
        assertEquals(0.dp, imeKeyHeight((-10).dp))
    }
}
