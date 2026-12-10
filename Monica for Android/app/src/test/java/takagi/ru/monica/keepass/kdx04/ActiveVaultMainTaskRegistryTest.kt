package takagi.ru.monica.keepass.kdx04

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.keepass.ActiveVaultMainTaskRegistry

class ActiveVaultMainTaskRegistryTest {
    @Test
    fun onlyLatestRegistrationMayConsume() {
        val registry = ActiveVaultMainTaskRegistry()
        val oldTask = registry.register()
        val newTask = registry.register()

        assertFalse(registry.consumeIfCurrent(oldTask))
        assertTrue(registry.consumeIfCurrent(newTask))
        assertFalse("a consumed registration must not authorize a second destroy", registry.consumeIfCurrent(newTask))
    }

    @Test
    fun returningToAnExistingInstanceSupersedesTheOtherTask() {
        val registry = ActiveVaultMainTaskRegistry()
        val taskA = registry.register()
        val taskB = registry.register()
        val taskAAgain = registry.register()

        assertFalse(registry.consumeIfCurrent(taskA))
        assertFalse(registry.consumeIfCurrent(taskB))
        assertTrue(registry.consumeIfCurrent(taskAAgain))
    }

    @Test
    fun unknownAndMissingTokensNeverRevokeTheCurrentTask() {
        val registry = ActiveVaultMainTaskRegistry()
        val current = registry.register()

        assertFalse(registry.consumeIfCurrent(null))
        assertFalse(registry.consumeIfCurrent(ActiveVaultMainTaskRegistry().register()))
        assertTrue("unknown tokens must leave the current registration intact", registry.consumeIfCurrent(current))
    }

    @Test
    fun clearDropsTheCurrentRegistration() {
        val registry = ActiveVaultMainTaskRegistry()
        val token = registry.register()

        registry.clear()

        assertFalse(registry.consumeIfCurrent(token))
    }
}
