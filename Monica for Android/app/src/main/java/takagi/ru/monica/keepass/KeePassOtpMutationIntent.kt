package takagi.ru.monica.keepass

import takagi.ru.monica.data.model.TotpData

/**
 * KeePass password entry OTP modification intent.
 * Explicitly distinguishes keeping, replacing, or deleting OTP fields.
 */
sealed interface KeePassOtpMutationIntent {
    /**
     * Preserves existing OTP fields on the entry (including unreadable or legacy formats).
     * Ordinary password edits must use this intent.
     */
    object Keep : KeePassOtpMutationIntent

    /**
     * Replaces the OTP representation with a protected `otp` URI and purges known legacy fields.
     */
    data class Replace(val totpData: TotpData) : KeePassOtpMutationIntent

    /**
     * Explicitly deletes the OTP representation by removing all known OTP fields from the entry.
     */
    object Delete : KeePassOtpMutationIntent
}
