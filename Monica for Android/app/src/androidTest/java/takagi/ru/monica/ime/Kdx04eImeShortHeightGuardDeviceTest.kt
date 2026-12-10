package takagi.ru.monica.ime

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Historical `:ime` crash: a window height below four key rows produced a negative
 * key height and `Corner size in Px can't be negative` in the capsule keys.
 */
class Kdx04eImeShortHeightGuardDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun keyboardDoesNotThrowWhenAvailableHeightIsShorterThanFourRows() {
        compose.setContent {
            Box(Modifier.height(40.dp)) {
                MonicaKeyboard(
                    modifier = Modifier.fillMaxSize(),
                    mode = MonicaKeyboardMode.LETTERS,
                    isUppercase = false,
                    pinDigits = emptyList(),
                    hideKeyFeedback = true,
                    onKeyPressed = {},
                    onBackspace = {},
                    onDeleteAll = {},
                    onEnter = {},
                    onSpace = {},
                    onShiftToggle = {},
                    onKeyboardModeChange = {},
                    onSwitchInputMethod = {}
                )
            }
        }
        compose.onNodeWithTag("ime_key_grid").assertExists()
        val bounds = compose.onNodeWithTag("ime_key_enter").fetchSemanticsNode().boundsInRoot
        assertTrue("key height must not be negative", bounds.height >= 0f)
    }
}
