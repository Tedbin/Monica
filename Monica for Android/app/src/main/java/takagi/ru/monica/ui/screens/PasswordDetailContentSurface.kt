package takagi.ru.monica.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import takagi.ru.monica.R
import takagi.ru.monica.data.AppSettings
import takagi.ru.monica.data.CustomField
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.model.PasskeyBindingCodec
import takagi.ru.monica.keepass.ActiveVaultAttachmentBridge
import takagi.ru.monica.keepass.ActiveVaultAttachmentMetadata
import takagi.ru.monica.keepass.ActiveVaultAttachmentPreviewBridge
import takagi.ru.monica.keepass.VaultWriteOutcome
import takagi.ru.monica.keepass.ActiveVaultEmbeddedNoteView
import takagi.ru.monica.keepass.ActiveVaultEmbeddedWalletView
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultPasswordProjection
import takagi.ru.monica.keepass.ActiveVaultPresentationIdentity
import takagi.ru.monica.keepass.KeePassTotpCodec
import takagi.ru.monica.keepass.KeePassUrlCodec
import takagi.ru.monica.ui.components.ActionStrip
import takagi.ru.monica.ui.components.ActionStripItem
import takagi.ru.monica.ui.components.DetailCardSurface
import takagi.ru.monica.ui.components.MonicaExpandableContent
import takagi.ru.monica.ui.components.PasswordAuthenticatorCard
import takagi.ru.monica.ui.icons.MonicaIcons
import takagi.ru.monica.ui.password.PasswordStorageInfo
import takagi.ru.monica.utils.PasswordWebsiteCodec
import java.text.DateFormat
import java.util.Date

/**
 * Pure presentation surface for active KDBX password details.
 *
 * It reuses the original [PasswordDetailScreen] card components (Header, BasicInfo,
 * Website, PasswordList, Authenticator, CustomFields, Notes, Storage, Time)
 * without querying Room DAOs or requiring positive legacy IDs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PasswordDetailContentSurface(
    entry: ActiveVaultEntry,
    embeddedNotes: List<ActiveVaultEmbeddedNoteView>,
    embeddedWallet: List<ActiveVaultEmbeddedWalletView>,
    readOnly: Boolean,
    settings: AppSettings,
    databaseName: String,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onToggleFavorite: () -> Unit,
    isFavorite: Boolean = false,
    onAttachmentsChanged: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val handle = remember(entry.uuid) {
        ActiveVaultPresentationIdentity.handleFor(entry.uuid)
    }

    val passwordEntry = remember(entry, handle, isFavorite) {
        PasswordEntry(
            id = handle,
            title = entry.title,
            username = entry.userName,
            password = entry.password,
            website = entry.url,
            notes = entry.notes,
            isFavorite = isFavorite,
            createdAt = Date(entry.creationTimeMillis),
            updatedAt = Date(if (entry.lastModificationTimeMillis > 0L) entry.lastModificationTimeMillis else entry.creationTimeMillis),
        )
    }

    val storageInfo = remember(passwordEntry.id, databaseName, entry.groupPath) {
        listOf(
            PasswordStorageInfo(
                entryId = passwordEntry.id,
                containerKey = "keepass",
                locationKey = "keepass:${entry.groupPath}",
                source = context.getString(R.string.database_source_keepass),
                database = databaseName,
                folderPath = entry.groupPath.ifBlank { "/" },
            )
        )
    }

    val dateFormatter = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val createdAtText = remember(entry.creationTimeMillis) {
        if (entry.creationTimeMillis > 0L) dateFormatter.format(Date(entry.creationTimeMillis)) else "-"
    }
    val updatedAtText = remember(entry.lastModificationTimeMillis, entry.creationTimeMillis) {
        val stamp = if (entry.lastModificationTimeMillis > 0L) entry.lastModificationTimeMillis else entry.creationTimeMillis
        if (stamp > 0L) dateFormatter.format(Date(stamp)) else "-"
    }

    val visibleCustomFieldPairs = remember(entry) {
        ActiveVaultPasswordProjection.visibleCustomFields(entry)
    }
    val passkeyBindingSummaries = remember(entry.customFields) {
        PasskeyBindingCodec.decodeList(
            entry.customFields[takagi.ru.monica.passkey.ActiveVaultPasskeyFields
                .FIELD_MONICA_PASSKEY_BINDINGS].orEmpty()
        ).map { binding ->
            listOf(
                binding.rpName.ifBlank { binding.rpId },
                binding.userDisplayName.ifBlank { binding.userName },
            ).filter { it.isNotBlank() }.joinToString(" · ")
        }.filter { it.isNotBlank() }
    }
    val customFields = remember(visibleCustomFieldPairs, passwordEntry.id) {
        visibleCustomFieldPairs.mapIndexed { index, (label, value) ->
            CustomField(
                id = handle + index + 1,
                entryId = passwordEntry.id,
                title = label,
                value = value,
                isProtected = label in entry.protectedCustomFields ||
                    KeePassTotpCodec.isSecretField(label),
                sortOrder = index,
            )
        }
    }
    val customFieldsVisibility = remember(entry.uuid) { mutableStateMapOf<Long, Boolean>() }
    val historyEntries = remember(entry.uuid, entry.history, passwordEntry.id) {
        ActiveVaultPasswordProjection.toHistoryEntries(entry, passwordEntry.id)
    }
    val historyVisibility = remember(entry.uuid) { mutableStateMapOf<Long, Boolean>() }

    val totpData = remember(entry.customFields) {
        KeePassTotpCodec.parseFields(
            getField = { entry.customFields[it].orEmpty() },
            issuer = entry.title,
            accountName = entry.userName,
            link = entry.url,
        )
    }

    val websiteTargets = remember(entry.url, entry.customFields) {
        KeePassUrlCodec.extractUrls(entry.url, entry.customFields)
            .flatMap { normalizeWebsiteUrls(it) }
            .distinct()
    }

    val displayTopTitle = remember(passwordEntry.title, passwordEntry.website) {
        PasswordWebsiteCodec.formatDisplayTitle(passwordEntry.title, passwordEntry.website)
    }.ifBlank { stringResource(R.string.untitled) }

    val bottomClearance = takagi.ru.monica.ui.main.layout.floatingBottomNavClearance()

    Scaffold(
        modifier = modifier.testTag("active_vault_detail_scaffold"),
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = displayTopTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("kdx06a_active_back"),
                    ) {
                        Icon(
                            imageVector = MonicaIcons.Navigation.back,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = Color.Transparent,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
        bottomBar = {},
        floatingActionButton = {
            ActionStrip(
                modifier = Modifier.padding(bottom = bottomClearance),
                actions = buildList {
                    add(
                        ActionStripItem(
                            icon = if (isFavorite) MonicaIcons.Status.favorite else MonicaIcons.Status.favoriteBorder,
                            contentDescription = stringResource(R.string.favorite),
                            onClick = onToggleFavorite,
                            tint = if (isFavorite) MaterialTheme.colorScheme.primary else null,
                        )
                    )
                    if (!readOnly) {
                        add(
                            ActionStripItem(
                                icon = MonicaIcons.Action.edit,
                                contentDescription = stringResource(R.string.edit),
                                onClick = onEdit,
                                testTag = "kdx06b_edit",
                            )
                        )
                        add(
                            ActionStripItem(
                                icon = MonicaIcons.Action.delete,
                                contentDescription = stringResource(R.string.delete),
                                onClick = onDelete,
                                tint = MaterialTheme.colorScheme.error,
                                testTag = "kdx06b_delete",
                            )
                        )
                    }
                },
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        },
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .testTag("kdx06a_active_detail"),
            contentPadding = PaddingValues(
                start = 14.dp,
                top = 14.dp,
                end = 14.dp,
                bottom = 14.dp + bottomClearance + 72.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("header") {
                HeaderSection(
                    entry = passwordEntry,
                    iconCardsEnabled = settings.iconCardsEnabled,
                    unmatchedIconHandlingStrategy = settings.unmatchedIconHandlingStrategy,
                )
            }

            if (passwordEntry.username.isNotBlank() || entry.password.isNotBlank() || totpData != null) {
                item("primary_credential") {
                    ProjectCredentialDetailCard(
                        rows = listOf(passwordEntry),
                        metadata = emptyMap(),
                        values = mapOf(passwordEntry.id to entry.password),
                        unavailable = emptyMap(),
                        context = context,
                        settings = settings,
                        onCreateSend = null,
                        onEdit = { onEdit() },
                        onDelete = {},
                        resolvedTotp = totpData?.let { passwordEntry to it },
                        onResyncUnreadable = {},
                        isResyncingUnreadable = false,
                    )
                }
            }

            if (websiteTargets.isNotEmpty()) {
                item("website") {
                    WebsiteCard(
                        websites = websiteTargets,
                        context = context,
                    )
                }
            }

            if (customFields.isNotEmpty()) {
                item("custom_fields") {
                    CustomFieldsCard(
                        fields = customFields,
                        visibilityState = customFieldsVisibility,
                        context = context,
                        onCreateSend = null,
                    )
                }
            }

            if (entry.notes.isNotBlank()) {
                item("notes") {
                    NotesCard(notes = entry.notes)
                }
            }

            item("password_history") {
                MonicaExpandableContent(expanded = historyEntries.isNotEmpty()) {
                    PasswordHistorySection(
                        history = historyEntries,
                        visibilityState = historyVisibility,
                        context = context,
                        canDeleteHistory = false,
                        onDeleteHistoryItem = {},
                        onClearHistory = {},
                        nativeKeePass = true,
                    )
                }
            }

            embeddedNotes.forEachIndexed { index, note ->
                item("embedded_note_$index") {
                    DetailCardSurface {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = note.title.ifBlank { stringResource(R.string.kdx08a_embedded_note) },
                                style = MaterialTheme.typography.titleMedium,
                            )
                            SelectionContainer {
                                Text(
                                    text = note.body,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            Text(
                                text = stringResource(R.string.kdx08a_embedded_note_read_only),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            embeddedWallet.forEachIndexed { index, wallet ->
                item("embedded_wallet_$index") {
                    DetailCardSurface {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = wallet.title.ifBlank { stringResource(R.string.nav_card_wallet) },
                                style = MaterialTheme.typography.titleMedium,
                            )
                            wallet.fields.filter { it.value.isNotBlank() }.forEach { field ->
                                if (field.secret) {
                                    takagi.ru.monica.ui.components.PasswordField(
                                        label = field.label,
                                        value = field.value,
                                        visible = false,
                                        onToggleVisibility = {},
                                        context = context,
                                    )
                                } else {
                                    takagi.ru.monica.ui.components.InfoField(
                                        label = field.label,
                                        value = field.value,
                                    )
                                }
                            }
                            if (wallet.notes.isNotBlank()) {
                                SelectionContainer {
                                    Text(
                                        text = wallet.notes,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.kdx08b_embedded_read_only),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (entry.attachments.isNotEmpty() || !readOnly) {
                item("attachments") {
                    ActiveVaultAttachmentsCard(
                        entry = entry,
                        readOnly = readOnly,
                        onChanged = onAttachmentsChanged,
                    )
                }
            }

            if (settings.passwordDetailSecurityAnalysisEnabled && entry.password.isNotBlank()) {
                item("security_analysis") {
                    PasswordDetailSecurityAnalysisCard(
                        hasTwoFactor = totpData != null,
                        hasBoundPasskey = passkeyBindingSummaries.isNotEmpty(),
                        passkeyAvailable = false,
                    )
                }
            }

            item("storage_info") {
                StorageInfoCard(
                    currentInfo = storageInfo.first(),
                    otherInfos = emptyList(),
                    onOpenPassword = {},
                    onEditPassword = { onEdit() },
                )
            }

            item("time_info") {
                TimeInfoCard(
                    createdAt = createdAtText,
                    updatedAt = updatedAtText,
                )
            }
        }
    }
}

private fun attachmentTypeIcon(attachment: ActiveVaultAttachmentMetadata): ImageVector = when {
    attachment.mimeType.startsWith("image/") -> Icons.Default.Image
    attachment.mimeType == "application/pdf" ||
        attachment.fileName.endsWith(".pdf", ignoreCase = true) -> Icons.Default.PictureAsPdf
    attachment.mimeType.startsWith("audio/") -> Icons.Default.Audiotrack
    attachment.mimeType.startsWith("video/") -> Icons.Default.Videocam
    else -> Icons.Default.Description
}

@Composable
private fun ActiveVaultAttachmentsCard(
    entry: ActiveVaultEntry,
    readOnly: Boolean,
    onChanged: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingDelete by remember { mutableStateOf<ActiveVaultAttachmentMetadata?>(null) }
    val addAttachment = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                }.getOrNull()
            }
            if (bytes == null) {
                Toast.makeText(context, R.string.attachment_open, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val fileName = uri.displayName(context)
            val result = withContext(Dispatchers.IO) {
                ActiveVaultAttachmentBridge.upload(
                    entryUuid = entry.uuid,
                    fileName = fileName,
                    bytes = bytes,
                    memoryProtection = true,
                )
            }
            bytes.fill(0)
            if (result is VaultWriteOutcome.Committed) {
                onChanged()
            } else {
                Toast.makeText(context, R.string.attachment_retry, Toast.LENGTH_SHORT).show()
            }
        }
    }
    DetailCardSurface {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PasswordDetailSectionHeader(
                icon = Icons.Default.AttachFile,
                title = stringResource(R.string.attachment_section_title_with_count, entry.attachments.size),
            )
            entry.attachments.forEach { attachment ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = attachmentTypeIcon(attachment),
                        contentDescription = stringResource(R.string.attachment_open),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .size(24.dp)
                            .testTag("kdx12_attachment_open"),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = attachment.fileName,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = android.text.format.Formatter.formatShortFileSize(
                                context,
                                attachment.sizeBytes,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = {
                            scope.launch {
                                val ready = withContext(Dispatchers.IO) {
                                    ActiveVaultAttachmentPreviewBridge.prepare(
                                        entryUuid = entry.uuid,
                                        attachmentId = attachment.attachmentId,
                                    )
                                }
                                val preview = (ready as? takagi.ru.monica.keepass.ActiveVaultPreviewResult.Success)
                                    ?.preview
                                val intent = preview?.let {
                                    ActiveVaultAttachmentPreviewBridge.createViewIntent(it.previewId)
                                }
                                try {
                                    if (preview != null && intent != null) {
                                        context.startActivity(intent)
                                    } else {
                                        Toast.makeText(context, R.string.attachment_open, Toast.LENGTH_SHORT).show()
                                    }
                                } catch (_: ActivityNotFoundException) {
                                    Toast.makeText(context, R.string.attachment_open, Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                    ) {
                        Text(stringResource(R.string.attachment_open))
                    }
                    if (!readOnly) {
                        IconButton(onClick = { pendingDelete = attachment }) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = stringResource(R.string.attachment_delete),
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
            if (!readOnly) {
                TextButton(
                    onClick = { addAttachment.launch(arrayOf("*/*")) },
                ) {
                    Text(stringResource(R.string.attachment_add))
                }
            }
        }
    }
    pendingDelete?.let { attachment ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.attachment_delete)) },
            text = { Text(attachment.fileName) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                ActiveVaultAttachmentBridge.delete(
                                    entryUuid = entry.uuid,
                                    attachmentId = attachment.attachmentId,
                                )
                            }
                            if (result is VaultWriteOutcome.Committed) {
                                onChanged()
                            } else {
                                Toast.makeText(context, R.string.attachment_retry, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.attachment_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

private fun Uri.displayName(context: Context): String {
    context.contentResolver.query(this, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) {
                    cursor.getString(index)?.takeIf { it.isNotBlank() }?.let { return it }
                }
            }
        }
    return lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "attachment"
}
