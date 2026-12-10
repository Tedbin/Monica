package takagi.ru.monica.keepass

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import takagi.ru.monica.R
import takagi.ru.monica.data.KeePassStorageLocation
import takagi.ru.monica.ui.components.MasterPasswordTextField
import takagi.ru.monica.utils.KeePassFileNameResolver
import takagi.ru.monica.viewmodel.LocalKeePassViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * KDX-07 single-vault start surface.
 *
 * First run shows the no-vault state with "open existing" and "create new".
 * Opening reuses the existing SAF picker, registration and remember-URI code;
 * the credential is only the one entered in this attempt. Unlocking navigates
 * to the existing home, whose password tab renders the active vault pane.
 */
@Composable
internal fun ActiveVaultStartScreen(
    viewModel: ActiveVaultStartViewModel,
    localKeePassViewModel: LocalKeePassViewModel,
    onVaultOpened: () -> Unit,
    onUseAppPassword: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsState()
    val operationState by localKeePassViewModel.operationState.collectAsState()
    val biometricUnlockInProgress by viewModel.biometricUnlockInProgress.collectAsState()

    var pendingOpenUri by remember { mutableStateOf<Uri?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var showSwitchDialog by remember { mutableStateOf(false) }
    var pickedKeyFile by remember { mutableStateOf<PickedKeyFile?>(null) }

    LaunchedEffect(Unit) { viewModel.refresh() }

    LaunchedEffect(state) {
        if (state is ActiveVaultStartState.Opened) {
            onVaultOpened()
        }
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsState()
    val windowInfo = LocalWindowInfo.current
    val windowFocused = windowInfo.isWindowFocused
    LaunchedEffect(
        lifecycleState,
        windowFocused,
        biometricUnlockInProgress,
        state,
        showCreateDialog,
        showSwitchDialog,
        pendingOpenUri,
    ) {
        if (!lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) ||
            !windowFocused ||
            biometricUnlockInProgress
        ) {
            return@LaunchedEffect
        }
        val current = state
        val act = context as? androidx.fragment.app.FragmentActivity ?: return@LaunchedEffect
        if (current is ActiveVaultStartState.Ready &&
            !showCreateDialog &&
            !showSwitchDialog &&
            pendingOpenUri == null
        ) {
            val dbId = current.database.databaseId
            // Biometric enrollment probing reads the AndroidKeyStore. Keep
            // it off the main thread so the start surface is already
            // responsive while the prompt is being prepared.
            val shouldPrompt = withContext(Dispatchers.IO) {
                viewModel.shouldAutoPromptBiometric(dbId)
            }
            if (shouldPrompt) {
                // A warm relaunch can reach RESUMED before the activity window
                // is actually focused. Launching the platform prompt in that
                // frame makes the system cancel it, which is exactly the
                // "first tap fails, second tap works" behaviour after exiting
                // with Back. Wait for one drawn frame and re-check focus.
                withFrameNanos { }
                if (act.window?.decorView?.hasWindowFocus() != true ||
                    act.isFinishing ||
                    act.isDestroyed
                ) {
                    return@LaunchedEffect
                }
                viewModel.unlockWithBiometric(act, auto = true)
            }
        }
    }

    val openDatabaseLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingOpenUri = uri
        }
    }
    val keyFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pickedKeyFile = PickedKeyFile.from(context, uri)
        }
    }
    val repairLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val current = state
        if (uri != null && current is ActiveVaultStartState.Unavailable) {
            // Re-grant access only; the credential still comes from the next
            // explicit unlock attempt.
            localKeePassViewModel.reauthorizeExternalSource(
                databaseId = current.database.databaseId,
                uri = uri,
            ) { viewModel.refresh() }
        }
    }

    val currentState = state
    val selectedDatabase = when (currentState) {
        is ActiveVaultStartState.Ready -> currentState.database
        is ActiveVaultStartState.OpenFailed -> currentState.database
        else -> null
    }
    val activity = context as? androidx.fragment.app.FragmentActivity
    val isBiometricAvailable by produceState(
        initialValue = false,
        selectedDatabase?.databaseId,
        activity,
    ) {
        value = if (selectedDatabase != null && activity != null) {
            withContext(Dispatchers.IO) {
                viewModel.isBiometricAvailable(selectedDatabase.databaseId)
            }
        } else {
            false
        }
    }

    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            StartCard(
                state = state,
                pickedKeyFile = pickedKeyFile,
                isBiometricAvailable = isBiometricAvailable,
                biometricUnlockInProgress = biometricUnlockInProgress,
                onBiometricUnlock = {
                    if (activity != null) {
                        viewModel.unlockWithBiometric(activity)
                    }
                },
                onOpenExisting = { openDatabaseLauncher.launch(arrayOf("*/*")) },
                onCreateNew = { showCreateDialog = true },
                onUnlock = { password ->
                    viewModel.unlock(password, pickedKeyFile?.asKeyFile(context))
                },
                onPickKeyFile = { keyFileLauncher.launch(arrayOf("*/*")) },
                onClearKeyFile = { pickedKeyFile = null },
                onCancelOpen = viewModel::cancelOpen,
                onDismissFailure = viewModel::dismissFailure,
                onSwitch = { showSwitchDialog = true },
                onReselectFile = { repairLauncher.launch(arrayOf("*/*")) },
                onUseAppPassword = onUseAppPassword,
            )
        }
    }

    pendingOpenUri?.let { uri ->
        ImportCredentialDialog(
            uri = uri,
            operationState = operationState,
            onDismiss = {
                pendingOpenUri = null
                localKeePassViewModel.clearOperationState()
            },
            onConfirm = { name, password, keyFileUri, userReadOnly ->
                localKeePassViewModel.importExternalDatabase(
                    name = name,
                    uri = uri,
                    password = password,
                    keyFileUri = keyFileUri,
                    keepKeyFileCopy = false,
                    requireWritePermission = false,
                    persistCredential = false,
                ) { databaseId ->
                    if (databaseId != null) {
                        if (userReadOnly) {
                            SharedPreferencesKeePassDatabaseAccessPolicy(context)
                                .setReadOnly(databaseId, true)
                        }
                        pendingOpenUri = null
                        pickedKeyFile = keyFileUri?.let { PickedKeyFile.from(context, it) }
                        viewModel.openRegistered(
                            databaseId = databaseId,
                            password = password,
                            keyFile = keyFileUri?.let { PickedKeyFile.from(context, it).asKeyFile(context) },
                        )
                    }
                }
            },
        )
    }

    if (showCreateDialog) {
        CreateDatabaseDialog(
            operationState = operationState,
            onDismiss = {
                showCreateDialog = false
                localKeePassViewModel.clearOperationState()
            },
            onConfirm = { name, password, keyFileUri ->
                localKeePassViewModel.createDatabase(
                    name = name,
                    password = password,
                    storageLocation = KeePassStorageLocation.INTERNAL,
                    keyFileUri = keyFileUri,
                    keepKeyFileCopy = false,
                    persistCredential = false,
                ) { databaseId ->
                    if (databaseId != null) {
                        showCreateDialog = false
                        viewModel.openRegistered(
                            databaseId = databaseId,
                            password = password,
                            keyFile = keyFileUri?.let { PickedKeyFile.from(context, it).asKeyFile(context) },
                        )
                    }
                }
            },
        )
    }

    if (showSwitchDialog) {
        SwitchVaultDialog(
            databases = state.databasesForPicker(),
            onDismiss = { showSwitchDialog = false },
            onSelect = { databaseId ->
                showSwitchDialog = false
                pickedKeyFile = null
                // Explicit switch: the coordinator locks the old vault before
                // selecting the new one.
                viewModel.switchTo(databaseId)
            },
        )
    }
}

private data class PickedKeyFile(
    val displayName: String,
    val uri: Uri,
) {
    fun asKeyFile(context: Context): ActiveVaultKeyFile = ActiveVaultKeyFile {
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull()
    }

    companion object {
        fun from(context: Context, uri: Uri): PickedKeyFile = PickedKeyFile(
            displayName = KeePassFileNameResolver.queryDisplayName(context.contentResolver, uri)
                ?: uri.lastPathSegment?.substringAfterLast('/')
                ?: "keyfile",
            uri = uri,
        )
    }
}

@Composable
private fun StartCard(
    state: ActiveVaultStartState,
    pickedKeyFile: PickedKeyFile?,
    isBiometricAvailable: Boolean = false,
    biometricUnlockInProgress: Boolean = false,
    onBiometricUnlock: () -> Unit = {},
    onOpenExisting: () -> Unit,
    onCreateNew: () -> Unit,
    onUnlock: (String) -> Unit,
    onPickKeyFile: () -> Unit,
    onClearKeyFile: () -> Unit,
    onCancelOpen: () -> Unit,
    onDismissFailure: () -> Unit,
    onSwitch: () -> Unit,
    onReselectFile: () -> Unit,
    onUseAppPassword: () -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }

    // A failed, unavailable or superseded attempt must not leave the typed
    // password in the field for the next attempt.
    LaunchedEffect(state) {
        when (state) {
            is ActiveVaultStartState.OpenFailed,
            is ActiveVaultStartState.Unavailable,
            is ActiveVaultStartState.Opening,
            ActiveVaultStartState.NoVault -> {
                password = ""
                passwordVisible = false
            }
            else -> Unit
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth(0.92f)
            .wrapContentHeight()
            .testTag(TAG_ROOT),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(16.dp))

            val forcedUnlocking = biometricUnlockInProgress &&
                state is ActiveVaultStartState.Ready
            if (forcedUnlocking) {
                val databaseName = (state as ActiveVaultStartState.Ready).database.name
                OpeningContent(databaseName = databaseName, onCancel = null)
            } else {
                when (state) {
                    ActiveVaultStartState.NoVault -> NoVaultContent(
                        onOpenExisting = onOpenExisting,
                        onCreateNew = onCreateNew,
                    )
                    is ActiveVaultStartState.Opening -> OpeningContent(
                        databaseName = state.database.name,
                        onCancel = onCancelOpen,
                    )
                    is ActiveVaultStartState.Opened -> OpeningContent(
                        databaseName = state.database.name,
                        onCancel = null,
                    )
                    is ActiveVaultStartState.Unavailable -> UnavailableContent(
                        state = state,
                        onReselectFile = onReselectFile,
                        onOpenExisting = onOpenExisting,
                        onDismissFailure = onDismissFailure,
                        onSwitch = onSwitch,
                    )
                    is ActiveVaultStartState.OpenFailed -> VaultContent(
                        state = state,
                        failure = state.failure,
                        onOpenExisting = onOpenExisting,
                        pickedKeyFile = pickedKeyFile,
                        password = password,
                        passwordVisible = passwordVisible,
                        onPasswordChange = { password = it },
                        onPasswordVisibleChange = { passwordVisible = it },
                        onUnlock = { onUnlock(password) },
                        onPickKeyFile = onPickKeyFile,
                        onClearKeyFile = onClearKeyFile,
                        onDismissFailure = onDismissFailure,
                        onSwitch = onSwitch,
                        onCreateNew = onCreateNew,
                    )
                    is ActiveVaultStartState.Ready -> VaultContent(
                        state = state,
                        failure = null,
                        onOpenExisting = onOpenExisting,
                        pickedKeyFile = pickedKeyFile,
                        password = password,
                        passwordVisible = passwordVisible,
                        onPasswordChange = { password = it },
                        onPasswordVisibleChange = { passwordVisible = it },
                        onUnlock = { onUnlock(password) },
                        onPickKeyFile = onPickKeyFile,
                        onClearKeyFile = onClearKeyFile,
                        onDismissFailure = onDismissFailure,
                        onSwitch = onSwitch,
                        onCreateNew = onCreateNew,
                    )
                }
            }

            if (isBiometricAvailable && !biometricUnlockInProgress &&
                (state is ActiveVaultStartState.Ready ||
                    state is ActiveVaultStartState.OpenFailed)
            ) {
                Spacer(Modifier.height(12.dp))
                FilledTonalButton(
                    onClick = onBiometricUnlock,
                    modifier = Modifier.fillMaxWidth().testTag(TAG_BIOMETRIC_UNLOCK),
                    shape = RoundedCornerShape(28.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Fingerprint,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.kdx07_quick_biometric_unlock))
                }
            }
        }
    }
}

@Composable
private fun NoVaultContent(
    onOpenExisting: () -> Unit,
    onCreateNew: () -> Unit,
) {
    Text(
        text = stringResource(R.string.kdx07_no_vault_title),
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
        modifier = Modifier.testTag(TAG_NO_VAULT),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(R.string.kdx07_no_vault_description),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(20.dp))
    Button(
        onClick = onOpenExisting,
        modifier = Modifier.fillMaxWidth().testTag(TAG_OPEN_EXISTING),
        shape = RoundedCornerShape(28.dp),
    ) {
        Text(stringResource(R.string.kdx07_open_existing))
    }
    Spacer(Modifier.height(8.dp))
    OutlinedButton(
        onClick = onCreateNew,
        modifier = Modifier.fillMaxWidth().testTag(TAG_CREATE_NEW),
        shape = RoundedCornerShape(28.dp),
    ) {
        Text(stringResource(R.string.kdx07_create_new))
    }
}

@Composable
private fun OpeningContent(databaseName: String, onCancel: (() -> Unit)?) {
    Text(
        text = databaseName,
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
        modifier = Modifier.testTag(TAG_DATABASE_NAME),
    )
    Spacer(Modifier.height(16.dp))
    CircularProgressIndicator()
    Spacer(Modifier.height(12.dp))
    Text(
        text = stringResource(R.string.kdx07_unlocking),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (onCancel != null) {
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onCancel, modifier = Modifier.testTag(TAG_CANCEL_OPEN)) {
            Text(stringResource(R.string.kdx07_cancel))
        }
    }
}

@Composable
private fun UnavailableContent(
    state: ActiveVaultStartState.Unavailable,
    onReselectFile: () -> Unit,
    onOpenExisting: () -> Unit,
    onDismissFailure: () -> Unit,
    onSwitch: () -> Unit,
) {
    Text(
        text = state.database.name,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.testTag(TAG_DATABASE_NAME),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = if (state.database.sourceAccess == ActiveVaultStartSourceAccess.PERMISSION_LOST) {
            stringResource(R.string.kdx07_permission_lost_title)
        } else {
            stringResource(R.string.kdx07_error_source_unavailable)
        },
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.error,
        textAlign = TextAlign.Center,
        modifier = Modifier.testTag(TAG_ERROR),
    )
    if (state.database.sourceAccess == ActiveVaultStartSourceAccess.PERMISSION_LOST) {
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.kdx07_permission_lost_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = onReselectFile,
            modifier = Modifier.fillMaxWidth().testTag(TAG_RESELECT_FILE),
            shape = RoundedCornerShape(28.dp),
        ) {
            Text(stringResource(R.string.kdx07_reselect_file))
        }
    }
    Spacer(Modifier.height(8.dp))
    OutlinedButton(
        onClick = onDismissFailure,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
    ) {
        Text(stringResource(R.string.kdx07_retry))
    }
    TextButton(onClick = onOpenExisting, modifier = Modifier.testTag(TAG_OPEN_EXISTING)) {
        Text(stringResource(R.string.kdx07_open_existing))
    }
    if (state.databases.size > 1) {
        TextButton(onClick = onSwitch, modifier = Modifier.testTag(TAG_SWITCH)) {
            Text(stringResource(R.string.kdx07_switch_vault))
        }
    }
}

@Composable
private fun VaultContent(
    state: ActiveVaultStartState.Ready,
    failure: ActiveVaultFailure?,
    onOpenExisting: () -> Unit,
    pickedKeyFile: PickedKeyFile?,
    password: String,
    passwordVisible: Boolean,
    onPasswordChange: (String) -> Unit,
    onPasswordVisibleChange: (Boolean) -> Unit,
    onUnlock: () -> Unit,
    onPickKeyFile: () -> Unit,
    onClearKeyFile: () -> Unit,
    onDismissFailure: () -> Unit,
    onSwitch: () -> Unit,
    onCreateNew: () -> Unit,
) {
    VaultCardBody(
        database = state.database,
        databases = state.databases,
        failure = failure,
        onOpenExisting = onOpenExisting,
        pickedKeyFile = pickedKeyFile,
        password = password,
        passwordVisible = passwordVisible,
        onPasswordChange = onPasswordChange,
        onPasswordVisibleChange = onPasswordVisibleChange,
        onUnlock = onUnlock,
        onPickKeyFile = onPickKeyFile,
        onClearKeyFile = onClearKeyFile,
        onDismissFailure = onDismissFailure,
        onSwitch = onSwitch,
        onCreateNew = onCreateNew,
    )
}

@Composable
private fun VaultContent(
    state: ActiveVaultStartState.OpenFailed,
    failure: ActiveVaultFailure?,
    onOpenExisting: () -> Unit,
    pickedKeyFile: PickedKeyFile?,
    password: String,
    passwordVisible: Boolean,
    onPasswordChange: (String) -> Unit,
    onPasswordVisibleChange: (Boolean) -> Unit,
    onUnlock: () -> Unit,
    onPickKeyFile: () -> Unit,
    onClearKeyFile: () -> Unit,
    onDismissFailure: () -> Unit,
    onSwitch: () -> Unit,
    onCreateNew: () -> Unit,
) {
    VaultCardBody(
        database = state.database,
        databases = state.databases,
        failure = failure,
        onOpenExisting = onOpenExisting,
        pickedKeyFile = pickedKeyFile,
        password = password,
        passwordVisible = passwordVisible,
        onPasswordChange = onPasswordChange,
        onPasswordVisibleChange = onPasswordVisibleChange,
        onUnlock = onUnlock,
        onPickKeyFile = onPickKeyFile,
        onClearKeyFile = onClearKeyFile,
        onDismissFailure = onDismissFailure,
        onSwitch = onSwitch,
        onCreateNew = onCreateNew,
    )
}

@Composable
private fun VaultCardBody(
    database: ActiveVaultStartDatabase,
    databases: List<ActiveVaultStartDatabase>,
    failure: ActiveVaultFailure?,
    onOpenExisting: () -> Unit,
    pickedKeyFile: PickedKeyFile?,
    password: String,
    passwordVisible: Boolean,
    onPasswordChange: (String) -> Unit,
    onPasswordVisibleChange: (Boolean) -> Unit,
    onUnlock: () -> Unit,
    onPickKeyFile: () -> Unit,
    onClearKeyFile: () -> Unit,
    onDismissFailure: () -> Unit,
    onSwitch: () -> Unit,
    onCreateNew: () -> Unit,
) {
    Text(
        text = database.name,
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
        modifier = Modifier.testTag(TAG_DATABASE_NAME),
    )
    Spacer(Modifier.height(4.dp))
    Text(
        text = if (database.readOnly) {
            stringResource(R.string.kdx07_read_only_badge)
        } else {
            stringResource(R.string.kdx07_writable_badge)
        },
        style = MaterialTheme.typography.labelMedium,
        color = if (database.readOnly) {
            MaterialTheme.colorScheme.tertiary
        } else {
            MaterialTheme.colorScheme.primary
        },
        modifier = Modifier.testTag(if (database.readOnly) TAG_READ_ONLY else TAG_WRITABLE),
    )
    if (failure != null) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = failureMessage(failure),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag(TAG_ERROR),
        )
        TextButton(onClick = onDismissFailure) {
            Text(stringResource(R.string.kdx07_retry))
        }
    }
    Spacer(Modifier.height(16.dp))
    MasterPasswordTextField(
        value = password,
        onValueChange = onPasswordChange,
        label = { Text(stringResource(R.string.kdx07_database_password_label)) },
        visible = passwordVisible,
        onVisibilityChange = onPasswordVisibleChange,
        enabled = true,
        imeAction = ImeAction.Done,
        modifier = Modifier.fillMaxWidth().testTag(TAG_PASSWORD),
    )
    Spacer(Modifier.height(8.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val keyFileLabel = when {
            pickedKeyFile != null -> pickedKeyFile.displayName
            database.requiresKeyFile -> stringResource(R.string.kdx07_remembered_key_file)
            else -> stringResource(R.string.kdx07_use_key_file)
        }
        Text(
            text = keyFileLabel,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).testTag(TAG_KEY_FILE),
        )
        TextButton(onClick = onPickKeyFile, modifier = Modifier.testTag(TAG_PICK_KEY_FILE)) {
            Text(stringResource(R.string.kdx07_pick_file))
        }
        if (pickedKeyFile != null) {
            TextButton(onClick = onClearKeyFile) {
                Text(stringResource(R.string.kdx07_clear_key_file))
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    Button(
        onClick = onUnlock,
        enabled = password.isNotEmpty() || pickedKeyFile != null || database.requiresKeyFile,
        modifier = Modifier.fillMaxWidth().testTag(TAG_UNLOCK),
        shape = RoundedCornerShape(28.dp),
    ) {
        Text(stringResource(R.string.kdx07_unlock))
    }
    Spacer(Modifier.height(8.dp))
    if (databases.size > 1) {
        TextButton(onClick = onSwitch, modifier = Modifier.testTag(TAG_SWITCH)) {
            Text(stringResource(R.string.kdx07_switch_vault))
        }
    }
    TextButton(onClick = onOpenExisting, modifier = Modifier.testTag(TAG_OPEN_EXISTING)) {
        Text(stringResource(R.string.kdx07_open_existing))
    }
    TextButton(onClick = onCreateNew, modifier = Modifier.testTag(TAG_CREATE_NEW)) {
        Text(stringResource(R.string.kdx07_create_new))
    }
}

@Composable
private fun ImportCredentialDialog(
    uri: Uri,
    operationState: LocalKeePassViewModel.OperationState,
    onDismiss: () -> Unit,
    onConfirm: (String, String, Uri?, Boolean) -> Unit,
) {
    val context = LocalContext.current
    val suggestedName = remember(uri) {
        KeePassFileNameResolver.databaseNameFromCandidates(
            displayName = KeePassFileNameResolver.queryDisplayName(context.contentResolver, uri),
            uriLastPathSegment = uri.lastPathSegment,
        ).orEmpty()
    }
    var name by remember(uri) { mutableStateOf(suggestedName) }
    var password by remember(uri) { mutableStateOf("") }
    var passwordVisible by remember(uri) { mutableStateOf(false) }
    var keyFileUri by remember(uri) { mutableStateOf<Uri?>(null) }
    var readOnly by remember(uri) { mutableStateOf(false) }
    val keyFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { picked -> if (picked != null) keyFileUri = picked }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.kdx07_open_dialog_title)) },
        text = {
            Column {
                TextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.kdx07_database_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag(TAG_IMPORT_NAME),
                )
                Spacer(Modifier.height(8.dp))
                MasterPasswordTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.kdx07_database_password_label)) },
                    visible = passwordVisible,
                    onVisibilityChange = { passwordVisible = it },
                    imeAction = ImeAction.Done,
                    modifier = Modifier.fillMaxWidth().testTag(TAG_IMPORT_PASSWORD),
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = keyFileUri?.lastPathSegment?.substringAfterLast('/')
                            ?: stringResource(R.string.kdx07_key_file_optional),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { keyFileLauncher.launch(arrayOf("*/*")) },
                        modifier = Modifier.testTag(TAG_IMPORT_KEY_FILE),
                    ) {
                        Text(stringResource(R.string.kdx07_pick_file))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable { readOnly = !readOnly }
                ) {
                    Checkbox(
                        checked = readOnly,
                        onCheckedChange = { readOnly = it }
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.kdx06a_open_read_only),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                (operationState as? LocalKeePassViewModel.OperationState.Error)?.let { error ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = error.message,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag(TAG_IMPORT_ERROR),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name, password, keyFileUri, readOnly) },
                enabled = name.isNotBlank() &&
                    (password.isNotEmpty() || keyFileUri != null) &&
                    operationState !is LocalKeePassViewModel.OperationState.Loading,
                modifier = Modifier.testTag(TAG_IMPORT_CONFIRM),
            ) {
                Text(stringResource(R.string.kdx07_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.kdx07_cancel))
            }
        },
    )
}

@Composable
private fun CreateDatabaseDialog(
    operationState: LocalKeePassViewModel.OperationState,
    onDismiss: () -> Unit,
    onConfirm: (String, String, Uri?) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var keyFileUri by remember { mutableStateOf<Uri?>(null) }
    val keyFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { picked -> if (picked != null) keyFileUri = picked }
    val mismatch = confirmPassword.isNotEmpty() && confirmPassword != password

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.kdx07_create_dialog_title)) },
        text = {
            Column {
                TextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.kdx07_database_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag(TAG_CREATE_NAME),
                )
                Spacer(Modifier.height(8.dp))
                MasterPasswordTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.kdx07_new_database_password)) },
                    visible = passwordVisible,
                    onVisibilityChange = { passwordVisible = it },
                    isError = mismatch,
                    imeAction = ImeAction.Next,
                    modifier = Modifier.fillMaxWidth().testTag(TAG_CREATE_PASSWORD),
                )
                Spacer(Modifier.height(8.dp))
                MasterPasswordTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it },
                    label = { Text(stringResource(R.string.kdx07_confirm_database_password)) },
                    visible = passwordVisible,
                    onVisibilityChange = { passwordVisible = it },
                    isError = mismatch,
                    supportingText = if (mismatch) {
                        { Text(stringResource(R.string.kdx07_database_password_mismatch)) }
                    } else {
                        null
                    },
                    imeAction = ImeAction.Done,
                    modifier = Modifier.fillMaxWidth().testTag(TAG_CREATE_CONFIRM_PASSWORD),
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = keyFileUri?.lastPathSegment?.substringAfterLast('/')
                            ?: stringResource(R.string.kdx07_key_file_optional),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { keyFileLauncher.launch(arrayOf("*/*")) },
                        modifier = Modifier.testTag(TAG_CREATE_KEY_FILE),
                    ) {
                        Text(stringResource(R.string.kdx07_pick_file))
                    }
                }
                (operationState as? LocalKeePassViewModel.OperationState.Error)?.let { error ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = error.message,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag(TAG_CREATE_ERROR),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name.trim(), password, keyFileUri) },
                enabled = name.isNotBlank() &&
                    password.isNotEmpty() &&
                    password == confirmPassword &&
                    operationState !is LocalKeePassViewModel.OperationState.Loading,
                modifier = Modifier.testTag(TAG_CREATE_CONFIRM),
            ) {
                Text(stringResource(R.string.kdx07_create_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.kdx07_cancel))
            }
        },
    )
}

@Composable
private fun SwitchVaultDialog(
    databases: List<ActiveVaultStartDatabase>,
    onDismiss: () -> Unit,
    onSelect: (Long) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.kdx07_switch_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                databases.forEachIndexed { index, database ->
                    TextButton(
                        onClick = { onSelect(database.databaseId) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("$TAG_SWITCH_ITEM_PREFIX$index"),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(
                                text = database.name,
                                style = MaterialTheme.typography.bodyLarge,
                                textAlign = TextAlign.Start,
                            )
                            Text(
                                text = when (database.sourceAccess) {
                                    ActiveVaultStartSourceAccess.PERMISSION_LOST ->
                                        stringResource(R.string.kdx07_permission_lost_title)
                                    ActiveVaultStartSourceAccess.UNAVAILABLE ->
                                        stringResource(R.string.kdx07_error_source_unavailable)
                                    ActiveVaultStartSourceAccess.AVAILABLE ->
                                        if (database.readOnly) {
                                            stringResource(R.string.kdx07_read_only_badge)
                                        } else {
                                            stringResource(R.string.kdx07_writable_badge)
                                        }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Start,
                            )
                        }
                    }
                    if (index != databases.lastIndex) {
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.kdx07_cancel))
            }
        },
    )
}

@Composable
private fun failureMessage(failure: ActiveVaultFailure): String = when (failure) {
    ActiveVaultFailure.InvalidCredential -> stringResource(R.string.kdx07_error_invalid_credential)
    ActiveVaultFailure.CorruptedSource -> stringResource(R.string.kdx07_error_corrupted)
    ActiveVaultFailure.SourceUnavailable -> stringResource(R.string.kdx07_error_source_unavailable)
    ActiveVaultFailure.CredentialSourceUnavailable ->
        stringResource(R.string.kdx07_error_key_file_unavailable)
    ActiveVaultFailure.LifecycleUnavailable -> stringResource(R.string.kdx07_error_lifecycle)
    ActiveVaultFailure.Locked,
    ActiveVaultFailure.Expired -> stringResource(R.string.kdx07_error_locked)
    else -> stringResource(R.string.kdx07_error_generic, failure.name)
}

private fun ActiveVaultStartState.databasesForPicker(): List<ActiveVaultStartDatabase> = when (this) {
    ActiveVaultStartState.NoVault -> emptyList()
    is ActiveVaultStartState.Ready -> databases
    is ActiveVaultStartState.OpenFailed -> databases
    is ActiveVaultStartState.Unavailable -> databases
    is ActiveVaultStartState.Opening -> listOf(database)
    is ActiveVaultStartState.Opened -> listOf(database)
}

private const val TAG_ROOT = "kdx07_root"
private const val TAG_NO_VAULT = "kdx07_no_vault"
private const val TAG_OPEN_EXISTING = "kdx07_open_existing"
private const val TAG_CREATE_NEW = "kdx07_create_new"
private const val TAG_DATABASE_NAME = "kdx07_database_name"
private const val TAG_READ_ONLY = "kdx07_read_only"
private const val TAG_WRITABLE = "kdx07_writable"
private const val TAG_PASSWORD = "kdx07_password"
private const val TAG_KEY_FILE = "kdx07_key_file"
private const val TAG_PICK_KEY_FILE = "kdx07_pick_key_file"
private const val TAG_UNLOCK = "kdx07_unlock"
private const val TAG_CANCEL_OPEN = "kdx07_cancel_open"
private const val TAG_ERROR = "kdx07_error"
private const val TAG_SWITCH = "kdx07_switch"
private const val TAG_SWITCH_ITEM_PREFIX = "kdx07_switch_item_"
private const val TAG_RESELECT_FILE = "kdx07_reselect_file"
private const val TAG_APP_PASSWORD = "kdx07_app_password"
private const val TAG_BIOMETRIC_UNLOCK = "kdx07_biometric_unlock"
private const val TAG_IMPORT_NAME = "kdx07_import_name"
private const val TAG_IMPORT_PASSWORD = "kdx07_import_password"
private const val TAG_IMPORT_KEY_FILE = "kdx07_import_key_file"
private const val TAG_IMPORT_CONFIRM = "kdx07_import_confirm"
private const val TAG_IMPORT_ERROR = "kdx07_import_error"
private const val TAG_CREATE_NAME = "kdx07_create_name"
private const val TAG_CREATE_PASSWORD = "kdx07_create_password"
private const val TAG_CREATE_CONFIRM_PASSWORD = "kdx07_create_confirm_password"
private const val TAG_CREATE_KEY_FILE = "kdx07_create_key_file"
private const val TAG_CREATE_CONFIRM = "kdx07_create_confirm"
private const val TAG_CREATE_ERROR = "kdx07_create_error"
