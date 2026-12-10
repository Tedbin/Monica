package takagi.ru.monica.ui.password

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import takagi.ru.monica.R
import takagi.ru.monica.data.PasswordEntry

class PasswordDetailDeleteFlowTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun detailDoesNotCompleteDeleteFlowBeforeDeleteOutcomeArrives() {
        val deleteOutcome = CompletableDeferred<PasswordDetailDeleteOutcome>()
        val navigationCount = mutableStateOf(0)
        val target = PasswordEntry(
            id = 42L,
            title = "Synthetic account",
            username = "user@example.invalid",
            password = "ciphertext",
            website = "https://example.invalid"
        )
        val currentTarget = mutableStateOf<PasswordEntry?>(target)
        val module = PasswordDetailDeleteModule(
            verifyMasterPassword = { true },
            executeDelete = { deleteOutcome.await() }
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deleteLabel = context.getString(R.string.delete)

        compose.setContent {
            MaterialTheme {
                PasswordDetailDeleteFlow(
                    target = currentTarget.value,
                    policy = PasswordDetailDeletePolicy(
                        skipIdentityVerification = false,
                        biometricEnabled = false,
                        biometricAvailable = false,
                        activityAvailable = false
                    ),
                    module = module,
                    onCancel = {},
                    onDeleted = {
                        currentTarget.value = null
                        navigationCount.value++
                    },
                    onDeleteRejected = { _, _ -> error("Delete should not reject") },
                    authenticateBiometric = { _, onFailure -> onFailure() }
                )
            }
        }

        compose.onAllNodesWithText(deleteLabel).onLast().performClick()
        compose.onNode(hasSetTextAction()).performTextInput("approved")
        compose.onAllNodesWithText(deleteLabel).onLast().performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(0, navigationCount.value) }

        compose.runOnIdle {
            deleteOutcome.complete(PasswordDetailDeleteOutcome.Deleted)
        }
        compose.waitUntil(5_000) { navigationCount.value == 1 }
        compose.runOnIdle { assertEquals(1, navigationCount.value) }
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
    }
}
