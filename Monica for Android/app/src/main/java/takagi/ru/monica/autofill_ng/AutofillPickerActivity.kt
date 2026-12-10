package takagi.ru.monica.autofill_ng

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import takagi.ru.monica.R
import takagi.ru.monica.autofill_ng.ui.toSafeComposeText
import takagi.ru.monica.data.AppSettings
import takagi.ru.monica.data.ThemeMode
import takagi.ru.monica.ui.theme.MonicaTheme
import takagi.ru.monica.utils.LocaleHelper
import takagi.ru.monica.utils.SettingsManager
import takagi.ru.monica.utils.StartupLanguageCache
import takagi.ru.monica.security.launchWithSecureStorage

/**
 * Metadata-only candidate picker for one active-vault request.
 *
 * Selecting a row starts authentication for that exact request token and
 * candidate identity; the picker never reads a password itself.
 */
class AutofillPickerActivity : ComponentActivity() {
    private lateinit var settingsManager: SettingsManager
    private var token: String? = null
    private var selectionPublished = false

    private val authenticate = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            selectionPublished = true
            setResult(Activity.RESULT_OK, result.data)
            finish()
        } else {
            cancelAndFinish()
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.setLocale(newBase, StartupLanguageCache.read(newBase)))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        launchWithSecureStorage { onSecureCreate(savedInstanceState) }
    }

    private fun onSecureCreate(savedInstanceState: Bundle?) {
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )
        settingsManager = SettingsManager(applicationContext)
        token = intent.getStringExtra(ActiveVaultAutofillExtras.EXTRA_REQUEST_TOKEN)
        val requestToken = token

        setContent {
            val settings by settingsManager.settingsFlow.collectAsState(initial = AppSettings())
            val systemDarkTheme = isSystemInDarkTheme()
            val darkTheme = when (settings.themeMode) {
                ThemeMode.SYSTEM -> systemDarkTheme
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }

            MonicaTheme(
                darkTheme = darkTheme,
                colorScheme = settings.colorScheme,
                customPrimaryColor = settings.customPrimaryColor,
                customSecondaryColor = settings.customSecondaryColor,
                customTertiaryColor = settings.customTertiaryColor,
                customNeutralColor = settings.customNeutralColor,
                customNeutralVariantColor = settings.customNeutralVariantColor,
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    AutofillPickerScreen(
                        requestToken = requestToken,
                        onSelectCandidate = { candidate ->
                            if (!requestToken.isNullOrBlank()) {
                                launchAuthentication(requestToken, candidate)
                            }
                        },
                        onDismiss = { cancelAndFinish() },
                    )
                }
            }
        }
    }

    private fun launchAuthentication(
        requestToken: String,
        candidate: ActiveVaultAutofillCandidate,
    ) {
        val intent = Intent(this, AutofillUnlockActivity::class.java).apply {
            putExtra(ActiveVaultAutofillExtras.EXTRA_REQUEST_TOKEN, requestToken)
            putExtra(ActiveVaultAutofillExtras.EXTRA_IDENTITY, candidate.identity)
        }
        authenticate.launch(intent)
    }

    private fun cancelAndFinish() {
        if (selectionPublished) return
        selectionPublished = true
        setResult(Activity.RESULT_CANCELED)
        finish()
    }
}

internal sealed interface AutofillPickerUiState {
    data object Loading : AutofillPickerUiState
    data object Locked : AutofillPickerUiState
    data class Expired(val reasonResId: Int) : AutofillPickerUiState
    data object Empty : AutofillPickerUiState
    data class Ready(
        val candidates: List<ActiveVaultAutofillCandidate>,
    ) : AutofillPickerUiState
}

@Composable
internal fun AutofillPickerScreen(
    requestToken: String?,
    onSelectCandidate: (ActiveVaultAutofillCandidate) -> Unit,
    onDismiss: () -> Unit,
) {
    var uiState by remember(requestToken) {
        mutableStateOf<AutofillPickerUiState>(AutofillPickerUiState.Loading)
    }

    LaunchedEffect(requestToken) {
        if (requestToken.isNullOrBlank()) {
            uiState = AutofillPickerUiState.Expired(R.string.autofill_picker_expired_desc)
            return@LaunchedEffect
        }
        val failure = ActiveVaultAutofillRequests.manager.confirmPublish(requestToken)
        if (failure != null) {
            uiState = when (failure) {
                ActiveVaultAutofillFailure.Locked,
                ActiveVaultAutofillFailure.SourceChanged ->
                    AutofillPickerUiState.Locked
                else ->
                    AutofillPickerUiState.Expired(R.string.autofill_picker_expired_desc)
            }
            return@LaunchedEffect
        }
        val candidates = ActiveVaultAutofillRequests.manager.candidates(requestToken)
        uiState = if (candidates.isEmpty()) {
            AutofillPickerUiState.Empty
        } else {
            AutofillPickerUiState.Ready(candidates = candidates)
        }
    }

    when (val state = uiState) {
        is AutofillPickerUiState.Loading -> {
            LoadingPickerContent(onDismiss = onDismiss)
        }
        is AutofillPickerUiState.Locked -> {
            VaultLockedContent(onDismiss = onDismiss)
        }
        is AutofillPickerUiState.Expired -> {
            RequestExpiredContent(
                reasonResId = state.reasonResId,
                onDismiss = onDismiss,
            )
        }
        is AutofillPickerUiState.Empty -> {
            EmptyCandidatesContent(onDismiss = onDismiss)
        }
        is AutofillPickerUiState.Ready -> {
            CandidatePickerContent(
                candidates = state.candidates,
                onSelect = onSelectCandidate,
                onDismiss = onDismiss,
            )
        }
    }
}

@Composable
internal fun LoadingPickerContent(onDismiss: () -> Unit) {
    BackHandler { onDismiss() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(36.dp),
                strokeWidth = 3.dp,
            )
            Text(
                text = stringResource(R.string.autofill_picker_loading),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun VaultLockedContent(onDismiss: () -> Unit) {
    BackHandler { onDismiss() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 440.dp)
                .wrapContentHeight(),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.size(56.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = stringResource(R.string.autofill_picker_locked_title),
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = stringResource(R.string.autofill_picker_locked_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(24.dp))

                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text(stringResource(R.string.close))
                }
            }
        }
    }
}

@Composable
internal fun RequestExpiredContent(
    reasonResId: Int,
    onDismiss: () -> Unit,
) {
    BackHandler { onDismiss() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 440.dp)
                .wrapContentHeight(),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.size(56.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.HourglassEmpty,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = stringResource(R.string.autofill_picker_expired_title),
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = stringResource(reasonResId),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(24.dp))

                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text(stringResource(R.string.close))
                }
            }
        }
    }
}

@Composable
internal fun EmptyCandidatesContent(onDismiss: () -> Unit) {
    BackHandler { onDismiss() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 440.dp)
                .wrapContentHeight(),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.size(56.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.SearchOff,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = stringResource(R.string.autofill_picker_empty_title),
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = stringResource(R.string.autofill_picker_empty_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(24.dp))

                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text(stringResource(R.string.close))
                }
            }
        }
    }
}

@Composable
internal fun CandidatePickerContent(
    candidates: List<ActiveVaultAutofillCandidate>,
    onSelect: (ActiveVaultAutofillCandidate) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var isAuthenticating by remember { mutableStateOf(false) }

    BackHandler {
        if (query.isNotEmpty()) {
            query = ""
        } else {
            onDismiss()
        }
    }

    val filtered = remember(candidates, query) {
        val needle = query.trim()
        if (needle.isEmpty()) {
            candidates
        } else {
            candidates.filter { candidate ->
                candidate.title.contains(needle, ignoreCase = true) ||
                    candidate.userNameHint.contains(needle, ignoreCase = true) ||
                    candidate.website.contains(needle, ignoreCase = true) ||
                    candidate.groupPath.contains(needle, ignoreCase = true)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.autofill_manual_entry_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.autofill_auth_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.semantics {
                    contentDescription = "Close"
                },
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.close),
                )
            }
        }

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                )
            },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.autofill_picker_clear_search),
                        )
                    }
                }
            },
            label = { Text(stringResource(R.string.search)) },
        )

        if (filtered.isEmpty()) {
            NoResultsContent(
                query = query,
                onClear = { query = "" },
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(filtered, key = { it.identity }) { candidate ->
                    CandidateCard(
                        candidate = candidate,
                        isAuthenticating = isAuthenticating,
                        onSelect = {
                            if (!isAuthenticating) {
                                isAuthenticating = true
                                onSelect(candidate)
                            }
                        },
                    )
                }

                if (isAuthenticating) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = stringResource(R.string.autofill_picker_authenticating),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CandidateCard(
    candidate: ActiveVaultAutofillCandidate,
    isAuthenticating: Boolean,
    onSelect: () -> Unit,
) {
    val titleSafe = candidate.title.toSafeComposeText()
    val usernameSafe = candidate.userNameHint.toSafeComposeText()
    val subtitleSafe = (candidate.website.ifBlank { candidate.groupPath }).toSafeComposeText()
    val accessibilityDesc = stringResource(
        R.string.autofill_candidate_desc,
        titleSafe,
        usernameSafe,
    )

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = accessibilityDesc },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        enabled = !isAuthenticating,
        onClick = onSelect,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Key,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.width(14.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = titleSafe,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                if (usernameSafe.isNotBlank()) {
                    Text(
                        text = usernameSafe,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (subtitleSafe.isNotBlank()) {
                    Text(
                        text = subtitleSafe,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
internal fun NoResultsContent(
    query: String,
    onClear: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Default.SearchOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(48.dp),
            )
            Text(
                text = stringResource(R.string.autofill_picker_no_results),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.autofill_picker_no_results_desc, query),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Button(
                onClick = onClear,
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(stringResource(R.string.autofill_picker_clear_search))
            }
        }
    }
}

@Preview(name = "Candidates Ready")
@Composable
private fun AutofillPickerReadyPreview() {
    MonicaTheme {
        Surface {
            CandidatePickerContent(
                candidates = listOf(
                    ActiveVaultAutofillCandidate(
                        identity = "id1",
                        databaseId = 1L,
                        nativeUuid = "uuid1",
                        title = "Google Account",
                        userNameHint = "user@gmail.com",
                        website = "https://accounts.google.com",
                        groupPath = "/Personal",
                    ),
                    ActiveVaultAutofillCandidate(
                        identity = "id2",
                        databaseId = 1L,
                        nativeUuid = "uuid2",
                        title = "GitHub",
                        userNameHint = "octocat",
                        website = "https://github.com/login",
                        groupPath = "/Work",
                    ),
                ),
                onSelect = {},
                onDismiss = {},
            )
        }
    }
}

@Preview(name = "Candidates Empty")
@Composable
private fun AutofillPickerEmptyPreview() {
    MonicaTheme {
        Surface {
            EmptyCandidatesContent(onDismiss = {})
        }
    }
}

@Preview(name = "Vault Locked")
@Composable
private fun AutofillPickerLockedPreview() {
    MonicaTheme {
        Surface {
            VaultLockedContent(onDismiss = {})
        }
    }
}

@Preview(name = "Search No Results")
@Composable
private fun AutofillPickerNoResultsPreview() {
    MonicaTheme {
        Surface {
            NoResultsContent(query = "NonExistentQuery", onClear = {})
        }
    }
}

@Preview(name = "Request Expired")
@Composable
private fun AutofillPickerExpiredPreview() {
    MonicaTheme {
        Surface {
            RequestExpiredContent(
                reasonResId = R.string.autofill_picker_expired_desc,
                onDismiss = {},
            )
        }
    }
}
