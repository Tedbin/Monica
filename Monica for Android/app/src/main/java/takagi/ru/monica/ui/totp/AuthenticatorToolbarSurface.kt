package takagi.ru.monica.ui.totp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import takagi.ru.monica.R
import takagi.ru.monica.ui.components.ExpressiveTopBar

/**
 * Pure presentation toolbar surface for the Authenticator tab.
 *
 * It restores the original Authenticator top bar layout (category icon, search capsule,
 * more action popup) and removes permanent OutlinedTextFields and cross-vault switches.
 */
@Composable
internal fun AuthenticatorToolbarSurface(
    title: String,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    isSearchExpanded: Boolean,
    onSearchExpandedChange: (Boolean) -> Unit,
    searchHint: String = stringResource(R.string.search_authenticator),
    readOnly: Boolean = false,
    onCategoryClick: () -> Unit,
    onSearchClick: () -> Unit = { onSearchExpandedChange(true) },
    onMoreClick: () -> Unit,
    moreMenuContent: @Composable () -> Unit,
    categoryMenuContent: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    ExpressiveTopBar(
        title = title,
        searchQuery = searchQuery,
        onSearchQueryChange = onSearchQueryChange,
        isSearchExpanded = isSearchExpanded,
        onSearchExpandedChange = onSearchExpandedChange,
        searchHint = searchHint,
        collapsedTitleEndPadding = 180.dp,
        footer = footer,
        modifier = modifier.testTag("authenticator_toolbar"),
        actions = {
            if (readOnly) {
                Text(
                    text = stringResource(R.string.kdx06a_read_only),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(end = 4.dp),
                )
            }
            IconButton(
                onClick = onCategoryClick,
                modifier = Modifier.testTag("authenticator_category_button"),
            ) {
                Icon(
                    imageVector = Icons.Default.Folder,
                    contentDescription = stringResource(R.string.category),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = onSearchClick,
                modifier = Modifier.testTag("authenticator_search_button"),
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = stringResource(R.string.search),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(
                    onClick = onMoreClick,
                    modifier = Modifier.testTag("authenticator_more_button"),
                ) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = stringResource(R.string.more_options),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                categoryMenuContent?.invoke()
                moreMenuContent()
            }
        }
    )
}
