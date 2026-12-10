package takagi.ru.monica.passkey

import android.content.Context
import androidx.credentials.provider.CallingAppInfo
import org.json.JSONArray
import org.json.JSONObject
import takagi.ru.monica.data.PasskeyEntry
import java.net.URI
import java.util.Locale

/** A malformed allow-list or missing RP must never turn into an unrestricted cross-RP discovery request. */
internal data class PasskeyGetRequestPolicy(
    val rpId: String?,
    val challenge: String,
    val allowedCredentialIds: Set<String>?,
) {
    fun allows(passkey: PasskeyEntry, callerRpId: String? = null): Boolean =
        allowsCredential(passkey.credentialId, passkey.rpId, callerRpId)

    fun allowsCredential(
        credentialId: String,
        credentialRpId: String,
        callerRpId: String? = null,
    ): Boolean {
        val effectiveRp = rpId ?: callerRpId?.takeIf { it.isNotBlank() } ?: return false
        if (!PasskeyRpIdNormalizer.isEquivalent(effectiveRp, credentialRpId)) return false
        if (allowedCredentialIds == null) return true
        val normalized = PasskeyCredentialIdCodec.normalize(credentialId) ?: return false
        return normalized in allowedCredentialIds
    }

    fun isSameCeremony(other: PasskeyGetRequestPolicy): Boolean =
        challenge == other.challenge &&
            if (rpId == null && other.rpId == null) true
            else PasskeyRpIdNormalizer.isEquivalent(rpId, other.rpId)

    companion object {
        fun extractOriginHost(origin: String?): String? {
            if (origin.isNullOrBlank()) return null
            return runCatching {
                val uri = URI(origin.trim())
                val scheme = uri.scheme?.lowercase(Locale.ROOT)
                val host = uri.host
                if (!host.isNullOrBlank() && (scheme == "https" || scheme == "http")) {
                    PasskeyRpIdNormalizer.normalize(host)
                } else null
            }.getOrNull()
        }

        fun resolveEffectiveRp(
            explicitRpId: String?,
            requestJson: String,
            context: Context? = null,
            callingAppInfo: CallingAppInfo? = null,
            trustedOrigin: String? = null,
            callingPackage: String? = null,
        ): String? {
            if (!explicitRpId.isNullOrBlank()) {
                return PasskeyRpIdNormalizer.normalize(explicitRpId)
            }

            // 1. Explicit trustedOrigin
            extractOriginHost(trustedOrigin)?.let { return it }
            if (trustedOrigin?.startsWith("android:") == true) {
                return trustedOrigin.trim()
            }

            // 2. Browser delegated origin via CallingAppInfo
            if (context != null && callingAppInfo != null) {
                val browserOrigin = PasskeyBrowserOrigin.read(context, callingAppInfo)
                extractOriginHost(browserOrigin)?.let { return it }
            }

            // 3. Native app caller
            if (callingAppInfo != null && !callingAppInfo.isOriginPopulated()) {
                val pkg = callingAppInfo.packageName.takeIf { it.isNotBlank() }
                if (!pkg.isNullOrBlank()) {
                    return PasskeyRpIdNormalizer.normalize(pkg)
                }
            }
            val fallbackPkg = callingPackage?.takeIf { it.isNotBlank() }
            if (!fallbackPkg.isNullOrBlank()) {
                return PasskeyRpIdNormalizer.normalize(fallbackPkg)
            }

            // 4. Request JSON origin field (fallback for tests and non-delegated web origins)
            runCatching {
                JSONObject(requestJson).optString("origin").takeIf { it.isNotBlank() }
            }.getOrNull()?.let { reqOrigin ->
                extractOriginHost(reqOrigin)?.let { return it }
                if (reqOrigin.startsWith("android:")) {
                    return reqOrigin.trim()
                }
            }

            // 5. Final fallback for native callingAppInfo if isOriginPopulated was false or unhandled
            if (callingAppInfo != null) {
                val pkg = callingAppInfo.packageName.takeIf { it.isNotBlank() }
                if (!pkg.isNullOrBlank()) {
                    return PasskeyRpIdNormalizer.normalize(pkg)
                }
            }

            return null
        }

        fun parse(
            requestJson: String,
            context: Context? = null,
            callingAppInfo: CallingAppInfo? = null,
            trustedOrigin: String? = null,
            callingPackage: String? = null,
        ): PasskeyGetRequestPolicy {
            val json = JSONObject(requestJson)
            val rawRpId = json.opt("rpId")
            val rawExplicitRp = when (rawRpId) {
                null, JSONObject.NULL -> null
                is String -> rawRpId.trim().takeIf { it.isNotEmpty() }
                else -> throw IllegalArgumentException("Invalid relying party ID")
            }
            val rpId = resolveEffectiveRp(
                explicitRpId = rawExplicitRp,
                requestJson = requestJson,
                context = context,
                callingAppInfo = callingAppInfo,
                trustedOrigin = trustedOrigin,
                callingPackage = callingPackage,
            )
            val challenge = json.optString("challenge").takeIf { it.isNotBlank() }
            require(!challenge.isNullOrBlank()) { "Missing challenge" }
            var allowed: Set<String>? = null
            if (json.has("allowCredentials")) {
                val list = json.opt("allowCredentials") as? JSONArray
                    ?: throw IllegalArgumentException("Invalid allowCredentials")
                if (list.length() > 0) {
                    allowed = (0 until list.length()).map { index ->
                        val descriptor = list.optJSONObject(index)
                            ?: throw IllegalArgumentException("Invalid credential descriptor")
                        require(descriptor.opt("type") == "public-key") { "Invalid credential type" }
                        val id = descriptor.opt("id") as? String
                        require(id != null && PasskeyCredentialIdCodec.isValid(id)) { "Invalid credential ID" }
                        requireNotNull(PasskeyCredentialIdCodec.normalize(id))
                    }.toSet()
                }
            }
            return PasskeyGetRequestPolicy(rpId, challenge, allowed)
        }
    }
}
