package takagi.ru.monica.keepass.kdx04;

/**
 * KDX-04-B test-only wire protocol.
 *
 * The independent provider process loads only this Java class and the provider;
 * it never loads the production Kotlin authority. The main-process agent lives
 * in the instrumentation process and is the only holder of the production
 * authority. Transaction codes and bundle keys are duplicated here so the
 * provider stays self-contained.
 */
public final class Kdx04bIpcProtocol {
    private Kdx04bIpcProtocol() {}

    public static final int CODE_REQUEST_LEASE = 0x4b0401;
    public static final int CODE_READ = 0x4b0402;
    public static final int CODE_READ_LATE = 0x4b0403;
    public static final int CODE_COMPLETE = 0x4b0404;
    public static final int CODE_CANCEL = 0x4b0405;

    public static final String KEY_AGENT = "agent";
    public static final String KEY_REQUEST_ID = "requestId";
    public static final String KEY_PURPOSE = "purpose";
    public static final String KEY_TTL_MILLIS = "ttlMillis";
    public static final String KEY_EXPECTED_REVISION = "expectedRevision";
    public static final String KEY_LEASE_ID = "leaseId";
    public static final String KEY_PROVIDER_PID = "providerPid";
    public static final String KEY_DEATH_BINDER = "deathBinder";

    public static final String KEY_STATUS = "status";
    public static final String KEY_FAILURE = "failure";
    public static final String KEY_TITLES = "titles";
    public static final String KEY_USER_NAMES = "userNames";
    public static final String KEY_COUNT = "count";
    public static final String KEY_SESSION_ID = "sessionId";
    public static final String KEY_DATABASE_ID = "databaseId";
    public static final String KEY_SOURCE_ID = "sourceId";
    public static final String KEY_LOCK_GENERATION = "lockGeneration";
    public static final String KEY_SOURCE_REVISION = "sourceRevision";
    public static final String KEY_EXPIRES_AT_MILLIS = "expiresAtMillis";

    public static final String STATUS_OK = "ok";
    public static final String STATUS_FAILURE = "failure";

    public static final String METHOD_BIND_AGENT = "bind-agent";
    public static final String METHOD_STATUS = "status";
    public static final String METHOD_REQUEST_LEASE = "request-lease";
    public static final String METHOD_READ = "read";
    public static final String METHOD_READ_LATE = "read-late";
    public static final String METHOD_COMPLETE = "complete";
    public static final String METHOD_CANCEL = "cancel";
    public static final String METHOD_DIE = "die";
}
