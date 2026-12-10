package takagi.ru.monica.ui.lock

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import takagi.ru.monica.R
import takagi.ru.monica.ui.components.MasterPasswordTextField

/**
 * Full-window blocking unlock surface for an expired or revoked vault.
 *
 * It is a [Dialog] so it stays above already-open dialogs, sheets and menus of
 * the page underneath. Outside clicks are ignored and Back is routed to
 * [onExit], which sends the user to the app unlock page.
 */
@Composable
internal fun GlobalVaultUnlockOverlay(
    state: GlobalVaultUnlockUiState,
    onUnlock: (String) -> Unit,
    onBiometricUnlock: () -> Unit,
    onAutoBiometricUnlock: () -> Unit = {},
    onExit: () -> Unit,
) {
    Dialog(
        onDismissRequest = onExit,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            var password by remember { mutableStateOf("") }
            var passwordVisible by remember { mutableStateOf(false) }
            val focusRequester = remember { FocusRequester() }
            val canSubmit = !state.isUnlocking && state.databaseId != null
            val submit = { if (canSubmit) onUnlock(password) }
            val activity = LocalContext.current.findHostFragmentActivity()
            val hostView = LocalView.current
            val lifecycleOwner = LocalLifecycleOwner.current
            val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsState()
            val windowInfo = LocalWindowInfo.current
            val windowFocused = windowInfo.isWindowFocused

            LaunchedEffect(
                lifecycleState,
                windowFocused,
                state.databaseId,
                state.biometricAvailable,
                state.isUnlocking,
                state.errorMessage,
            ) {
                if (activity == null ||
                    !lifecycleState.isAtLeast(Lifecycle.State.RESUMED) ||
                    !windowFocused ||
                    state.databaseId == null ||
                    !state.biometricAvailable ||
                    state.isUnlocking ||
                    state.errorMessage != null
                ) {
                    return@LaunchedEffect
                }
                // A warm relaunch can reach RESUMED before the window is focused;
                // launching the platform prompt in that frame cancels it. This
                // surface owns its own dialog window, so check that window's
                // root view instead of the activity decor view.
                withFrameNanos { }
                if (!hostView.rootView.hasWindowFocus() ||
                    activity.isFinishing ||
                    activity.isDestroyed
                ) {
                    return@LaunchedEffect
                }
                onAutoBiometricUnlock()
            }

            LaunchedEffect(state.databaseId) {
                if (state.databaseId != null) {
                    delay(FOCUS_SETTLE_MILLIS)
                    runCatching { focusRequester.requestFocus() }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.vault_lock_overlay_title),
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.vault_lock_overlay_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(24.dp))
                MasterPasswordTextField(
                    value = password,
                    onValueChange = { password = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.kdx07_database_password_label)) },
                    visible = passwordVisible,
                    onVisibilityChange = { passwordVisible = it },
                    enabled = canSubmit,
                    focusRequester = focusRequester,
                    imeAction = ImeAction.Done,
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
                if (state.requiresKeyFile) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.kdx07_remembered_key_file),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                state.errorMessage?.let { message ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(modifier = Modifier.height(20.dp))
                Button(
                    onClick = submit,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = canSubmit,
                ) {
                    if (state.isUnlocking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = stringResource(R.string.kdx07_unlocking))
                    } else {
                        Text(text = stringResource(R.string.kdx07_unlock))
                    }
                }
                if (state.biometricAvailable) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onBiometricUnlock,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = canSubmit,
                    ) {
                        Text(text = stringResource(R.string.kdx07_quick_biometric_unlock))
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(onClick = onExit) {
                    Text(text = stringResource(R.string.vault_lock_overlay_exit))
                }
            }
        }
    }
}

private const val FOCUS_SETTLE_MILLIS = 150L

/**
 * Compose [Dialog] content receives a themed wrapper as its `LocalContext`, not
 * the raw activity, so a direct cast to [FragmentActivity] silently fails and
 * would leave the automatic biometric prompt permanently disarmed.
 */
internal fun Context.findHostFragmentActivity(): FragmentActivity? {
    var current: Context? = this
    while (current != null) {
        if (current is FragmentActivity) return current
        if (current !is ContextWrapper) return null
        val base = current.baseContext
        if (base === current) return null
        current = base
    }
    return null
}
