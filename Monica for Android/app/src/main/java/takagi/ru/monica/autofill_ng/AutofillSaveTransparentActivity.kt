package takagi.ru.monica.autofill_ng

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import takagi.ru.monica.R
import takagi.ru.monica.autofill_ng.core.AutofillLogger
import takagi.ru.monica.autofill_ng.ui.toSafeComposeText
import takagi.ru.monica.data.AppSettings
import takagi.ru.monica.data.ThemeMode
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure
import takagi.ru.monica.ui.theme.MonicaTheme
import takagi.ru.monica.utils.LocaleHelper
import takagi.ru.monica.utils.SettingsManager
import takagi.ru.monica.utils.StartupLanguageCache
import takagi.ru.monica.security.launchWithSecureStorage

/**
 * Confirms saving one autofill proposal to the active KDBX.
 *
 * The Activity receives only a token. The proposal (including the password)
 * stays in main-process memory and is written once through the unique KDX-06-B
 * writer; readonly sources are rejected before the mutation port is touched.
 */
class AutofillSaveTransparentActivity : FragmentActivity() {

    companion object {
        const val EXTRA_REQUEST_TOKEN = "monica_active_vault_save_token"
        const val RESULT_SAVED = Activity.RESULT_FIRST_USER
    }

    private lateinit var settingsManager: SettingsManager
    private var requestToken: String? = null
    private var resultPublished = false

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.setLocale(newBase, StartupLanguageCache.read(newBase)))
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        cancelAndFinish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getStringExtra(EXTRA_REQUEST_TOKEN).isNullOrBlank()) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        launchWithSecureStorage { onSecureCreate(savedInstanceState) }
    }

    private fun onSecureCreate(savedInstanceState: Bundle?) {
        settingsManager = SettingsManager(applicationContext)
        requestToken = intent.getStringExtra(EXTRA_REQUEST_TOKEN)
        val token = requestToken
        val preview = token?.let { ActiveVaultAutofillSaves.coordinator.preview(it) }
        if (token.isNullOrBlank() || preview == null) {
            AutofillLogger.w(
                "SAVE",
                "Save confirmation unavailable",
                metadata = mapOf(
                    "hasToken" to !token.isNullOrBlank(),
                    "previewReady" to (preview != null),
                ),
            )
            Toast.makeText(this, getString(R.string.autofill_save_locked), Toast.LENGTH_SHORT).show()
            cancelAndFinish()
            return
        }
        val readOnly = ActiveVaultAutofillSaves.coordinator.isReadOnly(token)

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
                oledPureBlackEnabled = settings.oledPureBlackEnabled,
                colorScheme = settings.colorScheme,
                customPrimaryColor = settings.customPrimaryColor,
                customSecondaryColor = settings.customSecondaryColor,
                customTertiaryColor = settings.customTertiaryColor,
                customNeutralColor = settings.customNeutralColor,
                customNeutralVariantColor = settings.customNeutralVariantColor,
            ) {
                SaveConfirmation(
                    preview = preview,
                    readOnly = readOnly,
                    onSave = { title, userName, password, website ->
                        performSave(token, title, userName, password, website)
                    },
                    onCancel = { cancelAndFinish() },
                )
            }
        }
    }

    private fun performSave(
        token: String,
        title: String,
        userName: String,
        password: String,
        website: String,
    ) {
        if (resultPublished) return
        if (ActiveVaultAutofillSaves.coordinator.isReadOnly(token)) {
            Toast.makeText(
                this,
                getString(R.string.autofill_save_read_only),
                Toast.LENGTH_LONG,
            ).show()
            cancelAndFinish()
            return
        }
        lifecycleScope.launch {
            val outcome = ActiveVaultAutofillSaves.coordinator.save(
                token = token,
                title = title,
                userName = userName,
                password = password,
                website = website,
            )
            if (resultPublished || isFinishing || isDestroyed) return@launch
            when (outcome) {
                is ActiveVaultAutofillSaveOutcome.Saved -> {
                    resultPublished = true
                    AutofillLogger.i("SAVE", "Autofill save committed")
                    setResult(RESULT_SAVED)
                    finish()
                }
                is ActiveVaultAutofillSaveOutcome.Rejected -> {
                    AutofillLogger.w(
                        "SAVE",
                        "Autofill save rejected",
                        metadata = mapOf(
                            "failure" to outcome.failure.name,
                            "detail" to (outcome.detail ?: ""),
                        ),
                    )
                    val message = when (outcome.failure) {
                        ActiveVaultWriteIdentityFailure.ReadOnly ->
                            R.string.autofill_save_read_only
                        ActiveVaultWriteIdentityFailure.Locked,
                        ActiveVaultWriteIdentityFailure.SourceChanged ->
                            R.string.autofill_save_locked
                        else -> R.string.legacy_ui_autofill_save_failed
                    }
                    Toast.makeText(this@AutofillSaveTransparentActivity, message, Toast.LENGTH_LONG).show()
                    cancelAndFinish()
                }
            }
        }
    }

    private fun cancelAndFinish() {
        if (resultPublished) return
        resultPublished = true
        setResult(Activity.RESULT_CANCELED)
        finish()
    }
}

@Composable
internal fun SaveConfirmation(
    preview: ActiveVaultAutofillSavePreview,
    readOnly: Boolean,
    onSave: (title: String, userName: String, password: String, website: String) -> Unit,
    onCancel: () -> Unit,
) {
    var saving by remember { mutableStateOf(false) }
    // Never place the proposal secret in SavedState: configuration changes
    // restore it from the in-memory coordinator token instead.
    var title by remember(preview.title) { mutableStateOf(preview.title) }
    var userName by remember(preview.userName) { mutableStateOf(preview.userName) }
    var password by remember(preview.password) { mutableStateOf(preview.password) }
    var website by remember(preview.website) { mutableStateOf(preview.website) }
    val canSave = !readOnly && title.isNotBlank() && password.isNotEmpty()

    BackHandler(enabled = !saving) {
        onCancel()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.5f))
            .systemBarsPadding()
            .imePadding()
            .padding(16.dp),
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
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(56.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Save,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = stringResource(R.string.autofill_save_title),
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )

                Spacer(modifier = Modifier.height(16.dp))

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = title,
                            onValueChange = { title = it },
                            label = { Text(stringResource(R.string.title)) },
                            singleLine = true,
                            enabled = !saving && !readOnly,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = userName,
                            onValueChange = { userName = it },
                            label = { Text(stringResource(R.string.username)) },
                            singleLine = true,
                            enabled = !saving && !readOnly,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text(stringResource(R.string.password)) },
                            singleLine = true,
                            enabled = !saving && !readOnly,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = website,
                            onValueChange = { website = it },
                            label = { Text(stringResource(R.string.website)) },
                            singleLine = true,
                            enabled = !saving && !readOnly,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (preview.packageName.isNotBlank()) {
                            Text(
                                text = preview.packageName.toSafeComposeText(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                if (readOnly) {
                    Spacer(modifier = Modifier.height(16.dp))
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = stringResource(R.string.autofill_save_read_only),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                if (saving) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val savingDesc = stringResource(R.string.autofill_save_saving)
                        CircularProgressIndicator(
                            modifier = Modifier
                                .size(24.dp)
                                .semantics { contentDescription = savingDesc },
                            strokeWidth = 2.5.dp,
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = savingDesc,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Button(
                        onClick = {
                            if (canSave) {
                                saving = true
                                onSave(title, userName, password, website)
                            }
                        },
                        enabled = canSave && !saving,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text(stringResource(R.string.confirm))
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                TextButton(
                    onClick = onCancel,
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text(stringResource(R.string.cancel))
                }
            }
        }
    }
}

@Preview(name = "Save Confirmation Normal")
@Composable
private fun SaveConfirmationPreview() {
    MonicaTheme {
        SaveConfirmation(
            preview = ActiveVaultAutofillSavePreview(
                title = "Example Account",
                userName = "user@example.com",
                password = "example-password",
                website = "https://example.com/login",
                packageName = "com.example.app",
            ),
            readOnly = false,
            onSave = { _, _, _, _ -> },
            onCancel = {},
        )
    }
}

@Preview(name = "Save Confirmation Read-Only")
@Composable
private fun SaveConfirmationReadOnlyPreview() {
    MonicaTheme {
        SaveConfirmation(
            preview = ActiveVaultAutofillSavePreview(
                title = "Example Account (Read-Only)",
                userName = "user@example.com",
                password = "example-password",
                website = "https://example.com/login",
                packageName = "com.example.app",
            ),
            readOnly = true,
            onSave = { _, _, _, _ -> },
            onCancel = {},
        )
    }
}
