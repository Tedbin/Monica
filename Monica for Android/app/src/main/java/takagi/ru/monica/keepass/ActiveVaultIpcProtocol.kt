package takagi.ru.monica.keepass

/**
 * Stable wire constants for [ActiveVaultReaderService].
 *
 * Replies never include exception messages, source paths or KDBX content.
 * [KEY_FAILURE] carries only the public [ActiveVaultFailure] name for
 * diagnostics; the integer [KEY_CODE] is the contract clients must branch on.
 */
internal object ActiveVaultIpcProtocol {
    const val INTERFACE_VERSION = 2

    const val CODE_OK = 0
    const val CODE_LOCKED = 1
    const val CODE_EXPIRED = 2
    const val CODE_REQUEST_COMPLETED = 3
    const val CODE_REQUEST_CANCELLED = 4
    const val CODE_UNKNOWN_LEASE = 5
    const val CODE_SOURCE_CHANGED = 6
    const val CODE_CALLER_REJECTED = 7
    const val CODE_GRANT_INVALID = 8
    const val CODE_PAYLOAD_TOO_LARGE = 9
    const val CODE_TOO_MANY_REQUESTS = 10
    const val CODE_VERSION_MISMATCH = 11
    const val CODE_INVALID_REQUEST = 12
    const val CODE_ENTRY_NOT_FOUND = 13
    const val CODE_LIFECYCLE_UNAVAILABLE = 14
    const val CODE_WRONG_PURPOSE = 15
    const val CODE_INTERNAL = 16
    const val CODE_UNLOCK_DENIED = 17
    const val CODE_UNLOCK_TIMEOUT = 18
    const val CODE_UNLOCK_CANCELLED = 19
    const val CODE_UNLOCK_PENDING = 20
    const val CODE_WRONG_PANEL = 21
    const val CODE_OTP_UNAVAILABLE = 22

    const val KEY_CLIENT_VERSION = "clientVersion"
    const val KEY_GRANT_HANDLE = "grantHandle"
    const val KEY_PURPOSE = "purpose"
    const val KEY_PANEL = "panel"
    const val KEY_REQUEST_ID = "requestId"
    const val KEY_LEASE_ID = "leaseId"
    const val KEY_QUERY = "query"
    const val KEY_ENTRY_UUID = "entryUuid"
    const val KEY_DATABASE_ID = "databaseId"
    const val KEY_DATABASE_NAME = "databaseName"
    const val KEY_CODE = "code"
    const val KEY_FAILURE = "failure"
    const val KEY_ENTRIES = "entries"
    const val KEY_ENTRY = "entry"
    const val KEY_EXPIRES_IN_MS = "expiresInMs"

    const val KEY_UUID = "uuid"
    const val KEY_TITLE = "title"
    const val KEY_USER_NAME = "userName"
    const val KEY_URL = "url"
    const val KEY_GROUP_PATH = "groupPath"
    const val KEY_PASSWORD = "password"
    const val KEY_NOTES = "notes"
    const val KEY_CUSTOM_KEYS = "customKeys"
    const val KEY_CUSTOM_VALUES = "customValues"

    const val KEY_PANEL_ENTRIES = "panelEntries"
    const val KEY_PANEL_ID = "panelId"
    const val KEY_SUBTITLE = "subtitle"
    const val KEY_TYPE_LABEL = "typeLabel"
    const val KEY_FAVORITE = "favorite"
    const val KEY_FIELD_LABELS = "fieldLabels"
    const val KEY_OTP_AVAILABLE = "otpAvailable"
    const val KEY_OTP_PERIOD_SECONDS = "otpPeriodSeconds"
    const val KEY_OTP_CODE = "otpCode"
    const val KEY_REMAINING_SECONDS = "remainingSeconds"
    const val KEY_PERIOD_SECONDS = "periodSeconds"
    const val KEY_FIELDS = "fields"
    const val KEY_FIELD_LABEL = "label"
    const val KEY_FIELD_VALUE = "value"

    const val MAX_ENTRIES = 50
    const val MAX_FIELD_CHARS = 4 * 1024
    const val MAX_TOTAL_CHARS = 64 * 1024
    const val MAX_QUERY_CHARS = 256
    const val MAX_UUID_CHARS = 128
    const val MAX_LEASES = 32
    const val MAX_LEASES_PER_CALLER = 2
    const val MAX_PANEL_FIELDS = 24
    const val MAX_PANEL_LABELS = 8
    const val MAX_PANEL_FIELD_CHARS = 2 * 1024
    const val MAX_PANEL_TOTAL_CHARS = 32 * 1024
    const val MAX_PANEL_ID_CHARS = 256
    const val LEASE_TTL_MILLIS = 60_000L

    fun codeFor(failure: ActiveVaultFailure): Int = when (failure) {
        ActiveVaultFailure.Locked -> CODE_LOCKED
        ActiveVaultFailure.Expired -> CODE_EXPIRED
        ActiveVaultFailure.RequestCompleted -> CODE_REQUEST_COMPLETED
        ActiveVaultFailure.RequestCancelled -> CODE_REQUEST_CANCELLED
        ActiveVaultFailure.UnknownLease -> CODE_UNKNOWN_LEASE
        ActiveVaultFailure.SourceChanged -> CODE_SOURCE_CHANGED
        ActiveVaultFailure.CallerRejected,
        ActiveVaultFailure.CrossVaultRejected,
        -> CODE_CALLER_REJECTED
        ActiveVaultFailure.WrongPurpose -> CODE_WRONG_PURPOSE
        ActiveVaultFailure.WrongPanel -> CODE_WRONG_PANEL
        ActiveVaultFailure.OtpUnavailable -> CODE_OTP_UNAVAILABLE
        ActiveVaultFailure.EntryNotFound -> CODE_ENTRY_NOT_FOUND
        ActiveVaultFailure.InvalidRequest,
        ActiveVaultFailure.InvalidCredential,
        ActiveVaultFailure.CredentialSourceUnavailable,
        ActiveVaultFailure.SourceUnavailable,
        ActiveVaultFailure.CorruptedSource,
        ActiveVaultFailure.Cancelled,
        ActiveVaultFailure.ReadOnly,
        ActiveVaultFailure.WriteUnavailable,
        ActiveVaultFailure.RequestIdReused,
        -> CODE_INVALID_REQUEST
        ActiveVaultFailure.LifecycleUnavailable -> CODE_LIFECYCLE_UNAVAILABLE
        ActiveVaultFailure.TooManyRequests -> CODE_TOO_MANY_REQUESTS
        ActiveVaultFailure.UnlockDenied -> CODE_UNLOCK_DENIED
        ActiveVaultFailure.UnlockTimeout -> CODE_UNLOCK_TIMEOUT
        ActiveVaultFailure.UnlockCancelled -> CODE_UNLOCK_CANCELLED
    }
}
