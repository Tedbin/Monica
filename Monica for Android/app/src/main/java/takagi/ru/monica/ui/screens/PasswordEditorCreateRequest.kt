package takagi.ru.monica.ui.screens

import takagi.ru.monica.data.model.OtpType
import takagi.ru.monica.utils.KeePassCustomFieldData

/**
 * Fields collected by the original password editor when it is hosted by the
 * active vault. The host converts them into its own write draft, so the UI
 * layer never exposes KDBX write types in a public signature.
 */
data class PasswordEditorCreateRequest(
    val title: String,
    val urls: List<String>,
    val userName: String,
    val password: String,
    val notes: String,
    val appName: String,
    val appPackageName: String,
    val favorite: Boolean,
    val customFields: List<KeePassCustomFieldData>,
    val otp: PasswordEditorOtpConfig?,
    val attachments: List<takagi.ru.monica.attachments.ui.AttachmentPendingDraft> = emptyList(),
    val walletAssets: List<PasswordEditorAsset> = emptyList(),
    val removedCustomFields: Set<String> = emptySet(),
    val clearOtp: Boolean = false,
)

/** One pending embedded-wallet asset, still owned by the editor's draft store. */
data class PasswordEditorAsset(
    val fileName: String,
    val openStream: () -> java.io.InputStream,
)

/** Editor OTP values, kept free of internal active-vault draft types. */
data class PasswordEditorOtpConfig(
    val secret: String,
    val issuer: String,
    val accountName: String,
    val period: Int,
    val digits: Int,
    val algorithm: String,
    val otpType: OtpType,
    val counter: Long,
    val pin: String,
)
