package takagi.ru.monica.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import takagi.ru.monica.R
import takagi.ru.monica.keepass.ConsolidationCandidate
import takagi.ru.monica.keepass.ConsolidationConflictStatus
import takagi.ru.monica.viewmodel.TotpViewModel

@Composable
fun KeePassOtpBindingDialog(viewModel: TotpViewModel) {
    val candidate by viewModel.pendingOtpBinding.collectAsState()
    candidate?.let { item ->
        var choice by remember(item) { mutableStateOf<TotpViewModel.OtpBindingChoice?>(null) }
        AlertDialog(
            onDismissRequest = { viewModel.completeOtpBinding(null) },
            title = {
                Column {
                    Text(stringResource(R.string.otp_binding_title))
                    Text(
                        stringResource(R.string.otp_binding_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                OtpCandidateOptions(item) { choice = it }
            } },
            confirmButton = { TextButton(enabled = choice != null, onClick = { viewModel.completeOtpBinding(choice) }) {
                Text(stringResource(R.string.otp_consolidation_apply))
            } },
            dismissButton = { TextButton(onClick = { viewModel.completeOtpBinding(null) }) { Text(stringResource(R.string.cancel)) } }
        )
    }
}

@Composable
private fun OtpCandidateOptions(candidate: ConsolidationCandidate, onChoice: (TotpViewModel.OtpBindingChoice?) -> Unit) {
    var useSource by remember(candidate) { mutableStateOf<Boolean?>(
        if (candidate.conflictStatus == ConsolidationConflictStatus.CONFLICT) null else candidate.recommendedUseSource
    ) }
    var removeSource by remember(candidate) { mutableStateOf(candidate.recommendedRemoveSource) }
    LaunchedEffect(useSource, removeSource) {
        onChoice(useSource?.let { TotpViewModel.OtpBindingChoice(it, removeSource) })
    }
    Text("${candidate.sourceItem.title} → ${candidate.targetPassword.title}", style = MaterialTheme.typography.titleSmall)
    Text(stringResource(when (candidate.conflictStatus) {
        ConsolidationConflictStatus.MATCHING -> R.string.otp_consolidation_matching
        ConsolidationConflictStatus.TARGET_EMPTY -> R.string.otp_consolidation_empty
        ConsolidationConflictStatus.CONFLICT -> R.string.otp_consolidation_conflict
    }))
    if (candidate.conflictStatus == ConsolidationConflictStatus.CONFLICT) {
        Row { RadioButton(selected = useSource == true, onClick = { useSource = true }); Text(stringResource(R.string.otp_consolidation_use_source)) }
        Row { RadioButton(selected = useSource == false, onClick = { useSource = false }); Text(stringResource(R.string.otp_consolidation_use_target)) }
    }
    if (candidate.hasExtraContent) {
        Text(stringResource(R.string.otp_consolidation_preserve_extra))
    } else if (candidate.sourceItem.id != 0L) {
        Row {
            Checkbox(checked = removeSource, onCheckedChange = { removeSource = it })
            Text(stringResource(when {
                candidate.sourceItem.id < 0 -> R.string.otp_consolidation_move_login
                candidate.isSameDatabase -> R.string.otp_consolidation_remove_source
                else -> R.string.otp_consolidation_move_source
            }))
        }
    }
    if (!candidate.isSameDatabase) Text(stringResource(R.string.otp_consolidation_cross_database))
}

/** Scanning is read-only. Every conflicting candidate requires an explicit choice before applying. */
@Composable
fun KeePassOtpConsolidationDialog(viewModel: TotpViewModel, databaseId: Long? = null, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var candidates by remember(databaseId) { mutableStateOf<List<ConsolidationCandidate>>(emptyList()) }
    val choices = remember(databaseId) { mutableStateMapOf<Long, TotpViewModel.OtpBindingChoice?>() }
    val results = remember(databaseId) { mutableStateMapOf<Long, String>() }
    var scanIssues by remember(databaseId) { mutableStateOf<List<takagi.ru.monica.keepass.ConsolidationScanIssue>>(emptyList()) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var scanVersion by remember { mutableIntStateOf(0) }
    val successRemoved = stringResource(R.string.otp_consolidation_removed)
    val successRetained = stringResource(R.string.otp_consolidation_retained)
    val failure = stringResource(R.string.save_failed)
    LaunchedEffect(databaseId, scanVersion) {
        busy = true
        error = null
        choices.clear()
        results.clear()
        try {
            val plan = withContext(Dispatchers.IO) { viewModel.boundOtpConsolidator.planConsolidation(databaseId) }
            candidates = plan.candidates
            scanIssues = plan.issues
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (e: Exception) { error = e.message ?: failure }
        finally { busy = false }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.otp_consolidation_title)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.otp_consolidation_preview))
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!busy && error == null && candidates.isEmpty() && scanIssues.isEmpty()) Text(stringResource(R.string.otp_consolidation_none))
                scanIssues.forEach { issue ->
                    Text(stringResource(R.string.otp_consolidation_skipped, issue.sourceTitle, issue.targetTitle), color = MaterialTheme.colorScheme.error)
                    if (issue.reason.isNotBlank()) Text(issue.reason)
                }
                candidates.forEach { candidate ->
                    key(candidate.sourceItem.id) {
                        if (!busy && candidate.sourceItem.id !in results) {
                            OtpCandidateOptions(candidate) { choices[candidate.sourceItem.id] = it }
                        } else {
                            Text("${candidate.sourceItem.title} → ${candidate.targetPassword.title}")
                        }
                        results[candidate.sourceItem.id]?.let { Text(it) }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && error == null && candidates.isNotEmpty() && results.isEmpty() &&
                    candidates.all { choices[it.sourceItem.id] != null },
                onClick = {
                    busy = true
                    scope.launch {
                        try {
                            for (candidate in candidates) {
                                val choice = requireNotNull(choices[candidate.sourceItem.id])
                                val result = withContext(Dispatchers.IO) {
                                    viewModel.boundOtpConsolidator.applyCandidate(candidate, choice.useSourceOtp, choice.removeSource)
                                }
                                results[candidate.sourceItem.id] = result.fold(
                                    { if (it.sourceRemoved) successRemoved else successRetained },
                                    { it.message ?: failure }
                                )
                            }
                        } finally { busy = false }
                    }
                }
            ) { Text(stringResource(R.string.otp_consolidation_apply)) }
        },
        dismissButton = {
            Row {
                TextButton(enabled = !busy, onClick = { scanVersion++ }) { Text(stringResource(R.string.otp_consolidation_scan)) }
                TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        }
    )
}
