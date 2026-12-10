package takagi.ru.monica.keepass

import takagi.ru.monica.data.model.OtpType
import takagi.ru.monica.data.model.TotpData
import takagi.ru.monica.util.TotpGenerator

/**
 * On-demand verification code for one active-vault OTP entry.
 *
 * The code and the OTP secret never leave main-process memory: they are not
 * part of the metadata index, not stored in SavedState, not logged and not
 * persisted. [Hotp] is a deliberate "unavailable" result that mirrors the IME
 * AUTHENTICATORS panel instead of inventing a counter value.
 */
internal sealed interface ActiveVaultOtpCode {
    data class Available(
        val code: String,
        val remainingSeconds: Int,
        val periodSeconds: Int,
    ) : ActiveVaultOtpCode

    /** HOTP needs a user-driven counter bump; this slice does not fake it. */
    data object Hotp : ActiveVaultOtpCode

    /** Missing, malformed or otherwise unusable OTP material. */
    data object Unavailable : ActiveVaultOtpCode
}

internal object ActiveVaultOtpProjection {
    fun resolve(
        entry: ActiveVaultEntry,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
    ): ActiveVaultOtpCode {
        val data = totpData(entry)
            ?: return ActiveVaultOtpCode.Unavailable
        return resolve(data, nowSeconds)
    }

    fun resolve(
        data: TotpData,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
    ): ActiveVaultOtpCode {
        if (data.otpType == OtpType.HOTP) return ActiveVaultOtpCode.Hotp
        return generateTotp(data, nowSeconds) ?: ActiveVaultOtpCode.Unavailable
    }

    /** Parses the entry's OTP material; the single source of OTP parsing. */
    internal fun totpData(entry: ActiveVaultEntry): TotpData? {
        val itemType = entry.customFields["MonicaItemType"].orEmpty().trim()
        if (itemType.isNotEmpty() &&
            !itemType.equals("TOTP", true) &&
            !itemType.equals("PASSWORD", true)
        ) {
            return null
        }
        val standard = KeePassTotpCodec.parseFields(
            getField = { name -> entry.customFields[name].orEmpty() },
            issuer = entry.title,
            accountName = entry.userName,
            link = entry.url,
        )
        val data = when {
            itemType.equals("TOTP", true) -> KeePassSecureItemPayload.resolveTotp(
                entry.customFields["MonicaItemData"].orEmpty(),
                standard,
            )
            else -> {
                val sidecar = entry.customFields["MonicaTotpData"].orEmpty()
                if (sidecar.isNotBlank()) {
                    KeePassSecureItemPayload.resolveTotp(sidecar, standard)
                } else {
                    standard
                }
            }
        } ?: return null
        return data.takeIf(::isUsableOtp)
    }

    fun isUsableOtp(data: TotpData): Boolean = when (data.otpType) {
        OtpType.MOTP -> data.secret.isNotBlank()
        else -> KeePassTotpCodec.isValidSecret(data.secret)
    }

    /** TOTP-only code; HOTP needs an explicit counter bump and is never faked here. */
    fun generateTotp(
        data: TotpData,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
    ): ActiveVaultOtpCode.Available? {
        if (data.otpType == OtpType.HOTP) return null
        val code = runCatching {
            TotpGenerator.generateOtp(data, currentSeconds = nowSeconds)
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val period = periodSeconds(data)
        val remaining = if (period > 0) {
            TotpGenerator.getRemainingSeconds(period, currentSeconds = nowSeconds)
        } else {
            0
        }
        return ActiveVaultOtpCode.Available(
            code = code,
            remainingSeconds = remaining,
            periodSeconds = period,
        )
    }

    fun periodSeconds(data: TotpData): Int = when (data.otpType) {
        OtpType.STEAM -> 30
        OtpType.MOTP -> 10
        else -> data.period.takeIf { it > 0 } ?: 30
    }
}
