package takagi.ru.monica.keepass

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * In-button progress that keeps the action label visible.
 *
 * Material3's indeterminate indicator carries its own 40.dp size, so both axes
 * must be constrained. Colouring it with [LocalContentColor] keeps it legible
 * on the disabled button used while a write is in flight.
 */
@Composable
internal fun ActiveVaultButtonProgress(
    label: String,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            strokeWidth = 2.dp,
            color = LocalContentColor.current,
        )
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}
