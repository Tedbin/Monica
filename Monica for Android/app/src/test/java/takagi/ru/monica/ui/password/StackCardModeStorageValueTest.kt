package takagi.ru.monica.ui.password

import org.junit.Assert.assertEquals
import org.junit.Test

class StackCardModeStorageValueTest {

    @Test
    fun `persisted modes round-trip`() {
        assertEquals(StackCardMode.AUTO, StackCardMode.fromStorageValue("AUTO"))
        assertEquals(StackCardMode.ALWAYS_EXPANDED, StackCardMode.fromStorageValue("ALWAYS_EXPANDED"))
        assertEquals(StackCardMode.ALWAYS_EXPANDED, StackCardMode.fromStorageValue("always_expanded"))
    }

    @Test
    fun `legacy never-stacked alias expands like always-expanded`() {
        assertEquals(StackCardMode.ALWAYS_EXPANDED, StackCardMode.fromStorageValue("NEVER_STACKED"))
    }

    @Test
    fun `unknown or empty values fall back to auto`() {
        assertEquals(StackCardMode.AUTO, StackCardMode.fromStorageValue(null))
        assertEquals(StackCardMode.AUTO, StackCardMode.fromStorageValue(""))
        assertEquals(StackCardMode.AUTO, StackCardMode.fromStorageValue("surprise"))
    }
}
