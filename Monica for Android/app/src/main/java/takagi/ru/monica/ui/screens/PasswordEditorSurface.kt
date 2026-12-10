package takagi.ru.monica.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import takagi.ru.monica.R
import takagi.ru.monica.data.LinkedAppBinding
import takagi.ru.monica.data.addOrReplaceLinkedAppBinding
import takagi.ru.monica.data.model.OtpType
import takagi.ru.monica.data.parseLinkedAppBindings
import takagi.ru.monica.data.removeLinkedAppBinding
import takagi.ru.monica.keepass.ActiveVaultContentFields
import takagi.ru.monica.keepass.ActiveVaultOtpDraft
import takagi.ru.monica.keepass.ActiveVaultPasswordEditorDraft
import takagi.ru.monica.ui.components.AppSelectorDialog
import takagi.ru.monica.ui.components.CredentialGeneratorSheet
import takagi.ru.monica.ui.components.LocalFilledEntryForm
import takagi.ru.monica.ui.components.MonicaModalBottomSheet
import takagi.ru.monica.ui.components.OtpParameterFields
import takagi.ru.monica.ui.components.OtpTypeSelector
import takagi.ru.monica.ui.components.OutlinedTextField
import takagi.ru.monica.ui.components.PasswordStrengthBadge
import takagi.ru.monica.ui.components.entryGroupShape
import takagi.ru.monica.ui.glass.GlassTints
import takagi.ru.monica.ui.glass.liquidGlassSurface
import takagi.ru.monica.ui.theme.LocalPowerSavePolicy
import takagi.ru.monica.ui.icons.MonicaIcons
import takagi.ru.monica.util.OtpParametersDraft
import takagi.ru.monica.util.TotpScanParseResult
import takagi.ru.monica.util.TotpUriParser
import takagi.ru.monica.utils.ClipboardUtils
import takagi.ru.monica.utils.KeePassCustomFieldData
import takagi.ru.monica.utils.PasswordStrengthAnalyzer

internal const val TAG_EDITOR_TITLE = "kdx06b_editor_title"
internal const val TAG_EDITOR_USERNAME = "kdx06b_editor_username"
internal const val TAG_EDITOR_PASSWORD = "kdx06b_editor_password"
internal const val TAG_EDITOR_URL = "kdx06b_editor_url"
internal const val TAG_EDITOR_NOTES = "kdx06b_editor_notes"
internal const val TAG_SAVE = "kdx06b_save"
internal const val TAG_CANCEL = "kdx06b_cancel"
private const val TAG_FAVORITE = "password_editor_favorite"

/**
 * Active KDBX password editor.
 *
 * Mirrors the legacy content-mode password form: a transparent top bar with
 * favourite action, one flat credentials group with leading icons, inline app
 * binding, password strength, OTP advanced settings and the notes/custom-field
 * sections. The surface stays free of Room and legacy ViewModel dependencies.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PasswordEditorSurface(
    isEditing: Boolean,
    databaseName: String,
    draft: ActiveVaultPasswordEditorDraft,
    saving: Boolean,
    onDraftChange: (ActiveVaultPasswordEditorDraft) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    onScanOtpQr: (() -> Unit)? = null,
    pendingQrResult: String? = null,
    onConsumePendingQrResult: () -> Unit = {},
    groupPaths: List<String> = emptyList(),
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var passwordVisible by remember { mutableStateOf(false) }
    var showGenerator by remember { mutableStateOf(false) }
    var generatorForUsername by remember { mutableStateOf(false) }
    var showDiscardDialog by remember { mutableStateOf(false) }
    var showAppSelector by remember { mutableStateOf(false) }
    var showOtpSettings by remember { mutableStateOf(false) }
    val customFieldVisibility = remember { mutableStateMapOf<Int, Boolean>() }
    val linkedAppBindings = remember(draft.appPackageName, draft.appName) {
        parseLinkedAppBindings(draft.appPackageName, draft.appName)
    }
    val customFieldNames = draft.customFields
        .map { it.title.trim() }
        .filter { it.isNotEmpty() }
    val customFieldError = when {
        customFieldNames.any(ActiveVaultContentFields::isReservedCustomFieldName) ->
            stringResource(R.string.kdx06b_custom_field_reserved)
        customFieldNames.size != customFieldNames.toSet().size ->
            stringResource(R.string.kdx06b_custom_field_duplicate)
        else -> null
    }

    LaunchedEffect(pendingQrResult) {
        val qrValue = pendingQrResult ?: return@LaunchedEffect
        val parsed = when (val scan = TotpUriParser.parseScannedContent(qrValue)) {
            is TotpScanParseResult.Single -> scan.item
            is TotpScanParseResult.Multiple -> scan.items.firstOrNull()
            else -> null
        }
        if (parsed != null) {
            val data = parsed.totpData
            onDraftChange(
                draft.copy(
                    title = draft.title.ifBlank { parsed.suggestedTitle },
                    userName = draft.userName.ifBlank { data.accountName },
                    otp = ActiveVaultOtpDraft.from(data),
                    clearOtp = false,
                    appPackageName = draft.appPackageName.ifBlank { data.associatedApp },
                )
            )
        }
        onConsumePendingQrResult()
    }

    fun handleBack() {
        if (!saving) {
            if (draft.title.isNotBlank() || draft.userName.isNotBlank() ||
                draft.password.isNotBlank() || draft.appPackageName.isNotBlank()
            ) {
                showDiscardDialog = true
            } else {
                onCancel()
            }
        }
    }

    fun currentOtp(): ActiveVaultOtpDraft = draft.otp ?: ActiveVaultOtpDraft(secret = "")

    fun applyOtpInput(value: String) {
        if (value.isBlank()) {
            onDraftChange(draft.copy(otp = null, clearOtp = true))
            return
        }
        val trimmed = value.trim()
        val looksLikeOtpUri = trimmed.startsWith("otpauth://", ignoreCase = true) ||
            (trimmed.contains("secret=", ignoreCase = true) && trimmed.contains("otp", ignoreCase = true))
        val parsed = if (looksLikeOtpUri) {
            when (val scan = TotpUriParser.parseScannedContent(trimmed)) {
                is TotpScanParseResult.Single -> scan.item
                is TotpScanParseResult.Multiple -> scan.items.firstOrNull()
                else -> null
            }
        } else {
            null
        }
        if (parsed != null) {
            val data = parsed.totpData
            onDraftChange(
                draft.copy(
                    title = draft.title.ifBlank { parsed.suggestedTitle },
                    userName = draft.userName.ifBlank { data.accountName },
                    otp = ActiveVaultOtpDraft.from(data),
                    clearOtp = false,
                    appPackageName = draft.appPackageName.ifBlank { data.associatedApp },
                )
            )
        } else {
            onDraftChange(
                draft.copy(
                    otp = currentOtp().copy(secret = value),
                    clearOtp = false,
                )
            )
        }
    }

    fun applyOtpType(type: OtpType) {
        val otp = currentOtp()
        val params = OtpParametersDraft(
            period = otp.period.toString(),
            digits = otp.digits.toString(),
            algorithm = otp.algorithm,
            counter = otp.counter.toString(),
            pin = otp.pin,
        ).selectType(type)
        onDraftChange(
            draft.copy(
                otp = otp.copy(
                    otpType = type,
                    period = params.period.toIntOrNull() ?: 30,
                    digits = params.digits.toIntOrNull() ?: 6,
                    algorithm = params.algorithm,
                ),
                clearOtp = false,
            )
        )
    }

    fun applyOtpParameters(params: OtpParametersDraft) {
        onDraftChange(
            draft.copy(
                otp = currentOtp().copy(
                    period = params.period.toIntOrNull() ?: 30,
                    digits = params.digits.toIntOrNull() ?: 6,
                    algorithm = params.algorithm,
                    counter = params.counter.toLongOrNull() ?: 0L,
                    pin = params.pin,
                ),
                clearOtp = false,
            )
        )
    }

    BackHandler(enabled = !saving) {
        handleBack()
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text(stringResource(R.string.confirm)) },
            text = { Text(stringResource(R.string.kdx06b_discard_changes)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDiscardDialog = false
                        onCancel()
                    }
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    if (showGenerator) {
        CredentialGeneratorSheet(
            username = generatorForUsername,
            suggestions = emptyList(),
            onDismiss = { showGenerator = false },
            onApply = { generated ->
                showGenerator = false
                if (generatorForUsername) {
                    onDraftChange(draft.copy(userName = generated))
                } else {
                    onDraftChange(draft.copy(password = generated))
                }
            }
        )
    }

    if (showAppSelector) {
        AppSelectorDialog(
            onDismiss = { showAppSelector = false },
            onAppSelected = { packageName, name ->
                val updated = addOrReplaceLinkedAppBinding(
                    draft.appPackageName,
                    draft.appName,
                    packageName,
                    name,
                )
                onDraftChange(
                    draft.copy(
                        appPackageName = updated.first,
                        appName = updated.second,
                    )
                )
                showAppSelector = false
            }
        )
    }

    if (showOtpSettings) {
        val otp = currentOtp()
        MonicaModalBottomSheet(onDismissRequest = { showOtpSettings = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.authenticator_key_optional),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    IconButton(
                        onClick = { showOtpSettings = false },
                        modifier = Modifier.testTag("password_otp_settings_done"),
                    ) {
                        Icon(Icons.Default.Check, stringResource(R.string.save))
                    }
                }
                OtpTypeSelector(type = otp.otpType, onChange = ::applyOtpType)
                OtpParameterFields(
                    type = otp.otpType,
                    draft = OtpParametersDraft(
                        period = otp.period.toString(),
                        digits = otp.digits.toString(),
                        algorithm = otp.algorithm,
                        counter = otp.counter.toString(),
                        pin = otp.pin,
                    ),
                    onChange = ::applyOtpParameters,
                )
                OutlinedTextField(
                    value = otp.issuer,
                    onValueChange = {
                        onDraftChange(draft.copy(otp = currentOtp().copy(issuer = it), clearOtp = false))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.issuer)) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = otp.accountName,
                    onValueChange = {
                        onDraftChange(draft.copy(otp = currentOtp().copy(accountName = it), clearOtp = false))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.account_name)) },
                    singleLine = true,
                )
            }
        }
    }

    val bottomClearance = takagi.ru.monica.ui.main.layout.floatingBottomNavClearance()
    Scaffold(
        modifier = modifier.fillMaxSize().imePadding(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(if (isEditing) R.string.edit_password_title else R.string.add_password_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = ::handleBack,
                        enabled = !saving,
                        modifier = Modifier.testTag(TAG_CANCEL),
                    ) {
                        Icon(
                            imageVector = MonicaIcons.Navigation.back,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { onDraftChange(draft.copy(favorite = !draft.favorite)) },
                        enabled = !saving,
                        modifier = Modifier
                            .testTag(TAG_FAVORITE)
                            .semantics { selected = draft.favorite },
                    ) {
                        Icon(
                            imageVector = if (draft.favorite) {
                                Icons.Default.Favorite
                            } else {
                                Icons.Default.FavoriteBorder
                            },
                            contentDescription = stringResource(R.string.favorite),
                            tint = if (draft.favorite) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = Color.Transparent,
                ),
            )
        },
        bottomBar = {},
        floatingActionButton = {
            val isPowerSave = LocalPowerSavePolicy.current.isPowerSaveMode
            val saveShape = RoundedCornerShape(24.dp)
            ExtendedFloatingActionButton(
                onClick = { if (customFieldError == null) onSave() },
                expanded = true,
                shape = saveShape,
                icon = {
                    if (saving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = if (isPowerSave) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Save,
                            contentDescription = stringResource(R.string.save),
                        )
                    }
                },
                text = { Text(stringResource(R.string.save)) },
                containerColor = if (isPowerSave) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                contentColor = if (isPowerSave) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
                elevation = FloatingActionButtonDefaults.elevation(
                    defaultElevation = if (isPowerSave) 6.dp else 0.dp,
                    pressedElevation = if (isPowerSave) 6.dp else 0.dp,
                    focusedElevation = if (isPowerSave) 6.dp else 0.dp,
                    hoveredElevation = if (isPowerSave) 8.dp else 0.dp
                ),
                modifier = Modifier
                    .testTag("password_editor_save")
                    .testTag(TAG_SAVE)
                    .padding(bottom = bottomClearance)
                    .then(
                        if (isPowerSave) Modifier else Modifier.liquidGlassSurface(
                            shape = saveShape,
                            tint = GlassTints.floatingAction(),
                            animateSheen = false
                        )
                    ),
            )
        }
    ) { paddingValues ->
        CompositionLocalProvider(LocalFilledEntryForm provides true) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(horizontal = 12.dp),
                contentPadding = PaddingValues(top = 8.dp, bottom = 120.dp + bottomClearance),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item {
                    EditorSectionLabel(
                        text = stringResource(R.string.storage_location),
                        modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
                    )
                }
                item {
                    PasswordEditorGroupPicker(
                        groupPath = draft.groupPath,
                        groupPaths = groupPaths,
                        databaseName = databaseName,
                        enabled = !saving,
                        onGroupPathChange = { onDraftChange(draft.copy(groupPath = it)) },
                    )
                }
                item { Spacer(Modifier.height(14.dp)) }
                item {
                    EditorSectionLabel(
                        text = stringResource(R.string.section_credentials),
                        modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
                    )
                }
                item {
                    OutlinedTextField(
                        value = draft.title,
                        onValueChange = { onDraftChange(draft.copy(title = it)) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("password_editor_title")
                            .testTag(TAG_EDITOR_TITLE),
                        label = { Text(stringResource(R.string.title_required)) },
                        leadingIcon = { Icon(Icons.Default.Label, null) },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        shape = editorFieldShape(topRounded = true, bottomRounded = false),
                    )
                }
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        val urls = listOf(draft.url) + draft.additionalUrls
                        urls.forEachIndexed { index, url ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedTextField(
                                    value = url,
                                    onValueChange = { updated ->
                                        if (index == 0) {
                                            onDraftChange(draft.copy(url = updated))
                                        } else {
                                            val next = draft.additionalUrls.toMutableList()
                                            next[index - 1] = updated
                                            onDraftChange(draft.copy(additionalUrls = next))
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .then(
                                            if (index == 0) {
                                                Modifier.testTag(TAG_EDITOR_URL)
                                            } else {
                                                Modifier
                                            }
                                        ),
                                    label = {
                                        Text(
                                            if (urls.size == 1) {
                                                stringResource(R.string.website_url)
                                            } else {
                                                "${stringResource(R.string.website_url)} ${index + 1}"
                                            }
                                        )
                                    },
                                    leadingIcon = { Icon(Icons.Default.Language, null) },
                                    trailingIcon = if (index > 0) {
                                        {
                                            IconButton(
                                                onClick = {
                                                    val next = draft.additionalUrls.toMutableList()
                                                    next.removeAt(index - 1)
                                                    onDraftChange(draft.copy(additionalUrls = next))
                                                },
                                                enabled = !saving,
                                            ) {
                                                Icon(
                                                    Icons.Default.Delete,
                                                    contentDescription = stringResource(R.string.delete),
                                                )
                                            }
                                        }
                                    } else {
                                        null
                                    },
                                    singleLine = true,
                                    enabled = !saving,
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Uri,
                                        imeAction = ImeAction.Next,
                                    ),
                                    shape = editorFieldShape(
                                        topRounded = false,
                                        bottomRounded = false,
                                    ),
                                )
                            }
                        }
                    }
                }
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(
                            onClick = {
                                onDraftChange(draft.copy(additionalUrls = draft.additionalUrls + ""))
                            },
                            modifier = Modifier.weight(1f),
                            enabled = !saving,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Icon(Icons.Default.Add, null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.add_url),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        PasswordAppBindingButton(
                            hasBindings = linkedAppBindings.isNotEmpty(),
                            onClick = { showAppSelector = true },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("password_editor_app_binding"),
                        )
                    }
                }
                if (linkedAppBindings.isNotEmpty()) {
                    item {
                        PasswordAppBindingChips(
                            linkedAppBindings = linkedAppBindings,
                            onOpenSelector = { showAppSelector = true },
                            onRemoveBinding = { packageName ->
                                val updated = removeLinkedAppBinding(
                                    draft.appPackageName,
                                    draft.appName,
                                    packageName,
                                )
                                onDraftChange(
                                    draft.copy(
                                        appPackageName = updated.first,
                                        appName = updated.second,
                                    )
                                )
                            },
                        )
                    }
                }
                item {
                    OutlinedTextField(
                        value = draft.userName,
                        onValueChange = { onDraftChange(draft.copy(userName = it)) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("password_editor_username")
                            .testTag(TAG_EDITOR_USERNAME),
                        label = { Text(stringResource(R.string.field_account)) },
                        leadingIcon = { Icon(Icons.Default.Person, null) },
                        trailingIcon = {
                            Row {
                                if (draft.userName.isNotEmpty()) {
                                    IconButton(onClick = {
                                        ClipboardUtils.copyToClipboard(
                                            context = context,
                                            text = draft.userName,
                                            label = context.getString(R.string.username),
                                            sensitive = true,
                                        )
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.username_copied),
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }) {
                                        Icon(
                                            Icons.Default.ContentCopy,
                                            contentDescription = stringResource(R.string.copy),
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                                IconButton(onClick = {
                                    generatorForUsername = true
                                    showGenerator = true
                                }) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = stringResource(R.string.generate_password),
                                    )
                                }
                            }
                        },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        shape = editorFieldShape(topRounded = false, bottomRounded = false),
                    )
                }
                item {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = draft.password,
                            onValueChange = { onDraftChange(draft.copy(password = it)) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("password_editor_password")
                                .testTag(TAG_EDITOR_PASSWORD),
                            label = { Text(stringResource(R.string.password)) },
                            leadingIcon = { Icon(Icons.Default.Lock, null) },
                            visualTransformation = if (passwordVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                Row {
                                    IconButton(onClick = {
                                        generatorForUsername = false
                                        showGenerator = true
                                    }) {
                                        Icon(
                                            imageVector = Icons.Default.Key,
                                            contentDescription = stringResource(R.string.generate_password),
                                        )
                                    }
                                    IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                        Icon(
                                            imageVector = if (passwordVisible) {
                                                Icons.Default.VisibilityOff
                                            } else {
                                                Icons.Default.Visibility
                                            },
                                            contentDescription = stringResource(
                                                if (passwordVisible) R.string.hide else R.string.show
                                            ),
                                        )
                                    }
                                }
                            },
                            singleLine = true,
                            enabled = !saving,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Next,
                            ),
                            shape = editorFieldShape(topRounded = false, bottomRounded = false),
                        )
                        if (draft.password.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 56.dp, end = 16.dp, top = 6.dp, bottom = 8.dp),
                            ) {
                                PasswordStrengthBadge(
                                    strength = PasswordStrengthAnalyzer.calculateStrength(draft.password),
                                )
                            }
                        }
                    }
                }
                item {
                    OutlinedTextField(
                        value = draft.otp?.secret.orEmpty(),
                        onValueChange = ::applyOtpInput,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("password_otp_secret"),
                        label = { Text(stringResource(R.string.authenticator_key_optional)) },
                        placeholder = { Text(stringResource(R.string.authenticator_key_hint)) },
                        leadingIcon = { Icon(Icons.Default.VpnKey, null) },
                        trailingIcon = {
                            Row {
                                if (onScanOtpQr != null) {
                                    IconButton(onClick = { onScanOtpQr?.invoke() }, enabled = !saving) {
                                        Icon(
                                            Icons.Default.QrCodeScanner,
                                            contentDescription = stringResource(R.string.scan_qr_code),
                                        )
                                    }
                                }
                                if (draft.otp != null) {
                                    IconButton(
                                        onClick = { showOtpSettings = true },
                                        enabled = !saving,
                                        modifier = Modifier.testTag("password_otp_settings"),
                                    ) {
                                        Icon(
                                            Icons.Default.MoreVert,
                                            contentDescription = stringResource(R.string.advanced_options),
                                        )
                                    }
                                }
                            }
                        },
                        supportingText = if (draft.otp?.otpType == OtpType.STEAM) {
                            { Text(stringResource(R.string.steam_uses_5_chars)) }
                        } else {
                            null
                        },
                        singleLine = true,
                        enabled = !saving,
                        shape = editorFieldShape(topRounded = false, bottomRounded = true),
                    )
                }
                item { Spacer(Modifier.height(16.dp)) }
                item {
                    EditorSectionLabel(
                        text = stringResource(R.string.notes),
                        modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
                    )
                }
                item {
                    OutlinedTextField(
                        value = draft.notes,
                        onValueChange = { onDraftChange(draft.copy(notes = it)) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 160.dp, max = 320.dp)
                            .testTag("password_editor_notes")
                            .testTag(TAG_EDITOR_NOTES),
                        label = { Text(stringResource(R.string.notes)) },
                        leadingIcon = { Icon(Icons.Default.Edit, null) },
                        minLines = 5,
                        maxLines = 12,
                        enabled = !saving,
                        shape = RoundedCornerShape(24.dp),
                    )
                }
                item { Spacer(Modifier.height(16.dp)) }
                item {
                    EditorSectionLabel(
                        text = stringResource(R.string.custom_fields),
                        modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
                    )
                }
                itemsIndexed(draft.customFields) { index, field ->
                    val fieldVisible = customFieldVisibility[index] == true
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = field.title,
                            onValueChange = { title ->
                                val next = draft.customFields.toMutableList()
                                next[index] = field.copy(title = title)
                                val nextRemoved = (
                                    if (field.title.isNotBlank() && field.title.trim() != title.trim()) {
                                        draft.removedCustomFields + field.title
                                    } else {
                                        draft.removedCustomFields
                                    }
                                    ) - title.trim()
                                onDraftChange(
                                    draft.copy(
                                        customFields = next,
                                        removedCustomFields = nextRemoved,
                                    )
                                )
                            },
                            modifier = Modifier.weight(0.45f),
                            label = { Text(stringResource(R.string.custom_field_name)) },
                            singleLine = true,
                            enabled = !saving,
                            shape = entryGroupShape(index, draft.customFields.size),
                        )
                        OutlinedTextField(
                            value = field.value,
                            onValueChange = { value ->
                                val next = draft.customFields.toMutableList()
                                next[index] = field.copy(value = value)
                                onDraftChange(draft.copy(customFields = next))
                            },
                            modifier = Modifier.weight(0.55f),
                            label = { Text(stringResource(R.string.custom_field_value)) },
                            singleLine = true,
                            enabled = !saving,
                            visualTransformation = if (field.isProtected && !fieldVisible) {
                                PasswordVisualTransformation()
                            } else {
                                VisualTransformation.None
                            },
                            trailingIcon = if (field.isProtected) {
                                {
                                    IconButton(
                                        onClick = {
                                            customFieldVisibility[index] = !fieldVisible
                                        }
                                    ) {
                                        Icon(
                                            imageVector = if (fieldVisible) {
                                                Icons.Default.VisibilityOff
                                            } else {
                                                Icons.Default.Visibility
                                            },
                                            contentDescription = stringResource(
                                                if (fieldVisible) {
                                                    R.string.custom_field_hide_content
                                                } else {
                                                    R.string.custom_field_show_content
                                                }
                                            ),
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                            shape = entryGroupShape(index, draft.customFields.size),
                        )
                        IconButton(
                            onClick = {
                                val removed = draft.customFields[index]
                                val next = draft.customFields.toMutableList()
                                next.removeAt(index)
                                val nextRemoved = if (removed.title.isNotBlank()) {
                                    draft.removedCustomFields + removed.title
                                } else {
                                    draft.removedCustomFields
                                }
                                onDraftChange(
                                    draft.copy(
                                        customFields = next,
                                        removedCustomFields = nextRemoved,
                                    )
                                )
                            }
                        ) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = stringResource(R.string.delete),
                            )
                        }
                    }
                }
                item {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        if (customFieldError != null) {
                            Text(
                                text = customFieldError,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                onDraftChange(
                                    draft.copy(
                                        customFields = draft.customFields + KeePassCustomFieldData(
                                            title = "",
                                            value = "",
                                            isProtected = false,
                                            sortOrder = draft.customFields.size,
                                        )
                                    )
                                )
                            },
                            enabled = !saving,
                            modifier = Modifier
                                .align(Alignment.End)
                                .padding(top = 6.dp),
                        ) {
                            Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text(stringResource(R.string.custom_field_add))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorSectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
}

private fun editorFieldShape(
    topRounded: Boolean,
    bottomRounded: Boolean,
): Shape = RoundedCornerShape(
    topStart = if (topRounded) 24.dp else 4.dp,
    topEnd = if (topRounded) 24.dp else 4.dp,
    bottomStart = if (bottomRounded) 24.dp else 4.dp,
    bottomEnd = if (bottomRounded) 24.dp else 4.dp,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PasswordEditorGroupPicker(
    groupPath: String,
    groupPaths: List<String>,
    databaseName: String,
    enabled: Boolean,
    onGroupPathChange: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val options = remember(groupPaths) { listOf("") + groupPaths }
    val ungroupedLabel = stringResource(R.string.kdx06b_ungrouped)
    ExposedDropdownMenuBox(
        expanded = expanded && enabled,
        onExpandedChange = { if (enabled) expanded = it },
    ) {
        OutlinedTextField(
            value = groupPath.ifBlank { ungroupedLabel },
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            label = { Text(stringResource(R.string.kdx08a_group)) },
            leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null) },
            supportingText = if (databaseName.isNotBlank()) {
                { Text(databaseName, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            } else {
                null
            },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded && enabled) },
            singleLine = true,
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth()
                .testTag("password_editor_group"),
            shape = RoundedCornerShape(24.dp),
        )
        ExposedDropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = { expanded = false },
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.ifBlank { ungroupedLabel }) },
                    onClick = {
                        expanded = false
                        onGroupPathChange(option)
                    },
                )
            }
        }
    }
}
