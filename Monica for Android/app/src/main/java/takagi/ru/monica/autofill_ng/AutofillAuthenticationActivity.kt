package takagi.ru.monica.autofill_ng

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import takagi.ru.monica.autofill_ng.core.AutofillLogger
import takagi.ru.monica.utils.LocaleHelper
import takagi.ru.monica.utils.StartupLanguageCache
import takagi.ru.monica.security.launchWithSecureStorage

/**
 * Compatibility entry point for the old autofill authentication contract.
 *
 * It accepts only an active-vault request token and native identity, and
 * delegates to [AutofillUnlockActivity]. Legacy extras that carried plaintext
 * username/password are ignored, so no credential can be replayed through an
 * Activity Intent.
 */
class AutofillAuthenticationActivity : AppCompatActivity() {
    private var resultPublished = false
    private val unlock = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (resultPublished) return@registerForActivityResult
        resultPublished = true
        setResult(result.resultCode, result.data)
        finish()
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.setLocale(newBase, StartupLanguageCache.read(newBase)))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        launchWithSecureStorage { onSecureCreate(savedInstanceState) }
    }

    private fun onSecureCreate(savedInstanceState: Bundle?) {
        val token = intent.getStringExtra(ActiveVaultAutofillExtras.EXTRA_REQUEST_TOKEN)
        val identity = intent.getStringExtra(ActiveVaultAutofillExtras.EXTRA_IDENTITY)
        if (token.isNullOrBlank() || identity.isNullOrBlank()) {
            AutofillLogger.w("AUTH", "Reject legacy autofill authentication without request identity")
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }
        unlock.launch(
            Intent(this, AutofillUnlockActivity::class.java).apply {
                putExtra(ActiveVaultAutofillExtras.EXTRA_REQUEST_TOKEN, token)
                putExtra(ActiveVaultAutofillExtras.EXTRA_IDENTITY, identity)
            },
        )
    }
}
