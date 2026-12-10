package takagi.ru.monica.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import takagi.ru.monica.ui.glass.GlassTints
import takagi.ru.monica.ui.theme.LocalPowerSavePolicy

/**
 * Corner treatment shared by every item card and its gesture container.
 * Keeping one shape prevents the outer swipe surface from exposing a second,
 * larger radius around the actual card.
 */
val MonicaItemCardShape = RoundedCornerShape(8.dp)

// ID-1 cards have an approximately 3.18 mm radius on a 53.98 mm short edge.
val BankCardShape = RoundedCornerShape(percent = 6)

/** Shared surface for compact vault items across list and tile layouts. */
@Composable
fun MonicaItemCard(
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    transparentContainer: Boolean = false,
    shape: androidx.compose.ui.graphics.Shape = MonicaItemCardShape,
    content: @Composable ColumnScope.() -> Unit
) {
    val isPowerSave = LocalPowerSavePolicy.current.isPowerSaveMode
    val glassTint = GlassTints.frostedCard(isSelected = isSelected)
    
    val containerColor = when {
        transparentContainer -> Color.Transparent
        isPowerSave -> if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer
        else -> glassTint.containerColor
    }

    val cardModifier = if (!isPowerSave && !transparentContainer) {
        modifier.border(glassTint.borderWidth, glassTint.borderBrush, shape)
    } else {
        modifier
    }

    Card(
        modifier = cardModifier,
        shape = shape,
        elevation = CardDefaults.cardElevation(defaultElevation = if (isPowerSave) 1.dp else 0.5.dp),
        colors = CardDefaults.cardColors(
            containerColor = containerColor
        ),
        content = content
    )
}
