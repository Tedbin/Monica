package takagi.ru.monica.keepass.kdx02b;

import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.os.Process;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * KDX-02-B test-only provider.
 *
 * It runs in a dedicated process, holds only the synthetic entries supplied by
 * the instrumented test, and never writes a KDBX source or a Room projection.
 * The test APK has a different UID from the target app, so a provider with
 * exported=false would be unreachable from AndroidJUnitRunner. This component
 * is therefore exported only to same-signature callers and rejects every other
 * package in code. It is declared only in the androidTest manifest.
 */
public final class Kdx02bTestVaultProvider extends ContentProvider {
    public static final String AUTHORITY = "takagi.ru.monica.test.kdx02b.vault";

    private static final String TARGET_PACKAGE = "takagi.ru.monica";
    private static final String ALLOWED_PURPOSE = "IME";
    private static final long SESSION_TTL_MILLIS = 10 * 60 * 1000L;

    private final Map<Long, Vault> vaults = new LinkedHashMap<>();
    private final Map<String, Request> requests = new LinkedHashMap<>();
    private final Map<String, Pending> pendingResponses = new LinkedHashMap<>();

    private Long activeVaultId;
    private long activeExpiresAtMillis;
    private long lockGeneration;
    private Panel panel;

    private String callerToken;
    private Integer callerUid;
    private Integer callerPid;
    private String processNonce = UUID.randomUUID().toString();
    private long sourceWriteCount;

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Caller caller = requireCaller();
        Bundle safeExtras = extras == null ? new Bundle() : new Bundle(extras);
        switch (method) {
            case "hello":
                return hello(caller);
            case "seed-vault":
                return seedVault(caller, safeExtras);
            case "open":
                return openVault(caller, safeExtras);
            case "begin-panel":
                return beginPanel(caller, safeExtras);
            case "begin-request":
                return beginRequest(caller, safeExtras);
            case "read":
                return read(caller, safeExtras);
            case "build":
                return build(caller, safeExtras);
            case "publish":
                return publish(caller, safeExtras);
            case "complete":
                return complete(caller, safeExtras);
            case "cancel":
                return cancel(caller, safeExtras);
            case "finish-panel":
                return finishPanel(caller, safeExtras);
            case "switch-input-target":
                return switchInputTarget(caller, safeExtras);
            case "lock":
                return lock(caller, safeExtras);
            case "write":
                return write(caller, safeExtras);
            case "simulate-source-change":
                return simulateSourceChange(caller, safeExtras);
            case "storage-probe":
                return storageProbe(caller, safeExtras);
            case "status":
                return status(caller, safeExtras);
            case "kill-process":
                return killProcess(caller, safeExtras);
            default:
                return failure("UnsupportedMethod");
        }
    }

    private Caller requireCaller() {
        int uid = Binder.getCallingUid();
        int pid = Binder.getCallingPid();
        PackageManager packageManager = getContext().getPackageManager();
        if (packageManager.checkSignatures(uid, Process.myUid()) != PackageManager.SIGNATURE_MATCH) {
            throw new SecurityException("KDX-02-B test provider requires a same-signature caller");
        }
        String[] packages = packageManager.getPackagesForUid(uid);
        boolean allowed = false;
        if (packages != null) {
            for (String packageName : packages) {
                if (TARGET_PACKAGE.equals(packageName) ||
                    getContext().getPackageName().equals(packageName)
                ) {
                    allowed = true;
                    break;
                }
            }
        }
        if (!allowed) {
            throw new SecurityException("Unexpected KDX-02-B test caller package");
        }
        return new Caller(uid, pid);
    }

    private Bundle hello(Caller caller) {
        callerToken = UUID.randomUUID().toString();
        callerUid = caller.uid;
        callerPid = caller.pid;
        Bundle result = success();
        result.putString("callerToken", callerToken);
        result.putString("processNonce", processNonce);
        result.putInt("providerUid", Process.myUid());
        result.putInt("providerPid", Process.myPid());
        result.putString("providerProcessName", processName());
        result.putInt("callerUid", caller.uid);
        result.putInt("callerPid", caller.pid);
        result.putLong("lockGeneration", lockGeneration);
        return result;
    }

    private Bundle seedVault(Caller caller, Bundle extras) {
        String failure = validateScope(caller, extras);
        if (failure != null) return failure(failure);
        long vaultId = extras.getLong("vaultId", Long.MIN_VALUE);
        String revision = extras.getString("sourceRevision");
        boolean readOnly = extras.getBoolean("readOnly", true);
        List<Entry> entries = parseEntries(extras, vaultId);
        if (vaultId == Long.MIN_VALUE || revision == null || entries == null) {
            return failure("InvalidRequest");
        }
        vaults.put(vaultId, new Vault(vaultId, revision, readOnly, entries));
        Bundle result = success();
        result.putLong("vaultId", vaultId);
        result.putString("sourceRevision", revision);
        result.putInt("entryCount", entries.size());
        return result;
    }

    private Bundle openVault(Caller caller, Bundle extras) {
        String failure = validateScope(caller, extras);
        if (failure != null) return failure(failure);
        long vaultId = extras.getLong("vaultId", Long.MIN_VALUE);
        String revision = extras.getString("sourceRevision");
        boolean readOnly = extras.getBoolean("readOnly", true);
        List<Entry> entries = parseEntries(extras, vaultId);
        if (vaultId == Long.MIN_VALUE || revision == null || entries == null) {
            return failure("InvalidRequest");
        }

        lockInternal();
        vaults.put(vaultId, new Vault(vaultId, revision, readOnly, entries));
        activeVaultId = vaultId;
        activeExpiresAtMillis = now() + SESSION_TTL_MILLIS;

        Bundle result = success();
        result.putLong("vaultId", vaultId);
        result.putString("sourceRevision", revision);
        result.putBoolean("readOnly", readOnly);
        result.putInt("entryCount", entries.size());
        result.putLong("lockGeneration", lockGeneration);
        return result;
    }

    private Bundle beginPanel(Caller caller, Bundle extras) {
        String failure = validateScope(caller, extras);
        if (failure != null) return failure(failure);
        if (activeVaultId == null) return failure("Locked");
        panel = new Panel(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        Bundle result = success();
        result.putString("panelId", panel.panelId);
        result.putString("targetId", panel.targetId);
        return result;
    }

    private Bundle beginRequest(Caller caller, Bundle extras) {
        String failure = validateScope(caller, extras);
        if (failure != null) return failure(failure);

        String requestId = extras.getString("requestId");
        long vaultId = extras.getLong("vaultId", Long.MIN_VALUE);
        String purpose = extras.getString("purpose");
        String expectedRevision = extras.getString("expectedRevision");
        long ttlMillis = extras.getLong("ttlMillis", 60_000L);
        String panelId = extras.getString("panelId");
        String targetId = extras.getString("targetId");
        if (requestId == null ||
            purpose == null ||
            expectedRevision == null ||
            panelId == null ||
            targetId == null
        ) {
            return failure("InvalidRequest");
        }

        Vault active = activeVault();
        if (active == null) return failure("Locked");
        Panel currentPanel = panel;
        if (currentPanel == null || !currentPanel.panelId.equals(panelId)) {
            return failure("PanelEnded");
        }
        if (!currentPanel.targetId.equals(targetId)) {
            return failure("InputTargetChanged");
        }
        Request existing = requests.get(requestId);
        if (existing != null) {
            return failure(existing.terminal != null ? existing.terminal : "RequestIdReused");
        }
        if (vaultId != active.vaultId) return failure("VaultMismatch");
        if (!ALLOWED_PURPOSE.equals(purpose)) return failure("PurposeNotAllowed");
        if (!expectedRevision.equals(active.sourceRevision)) return failure("SourceChanged");

        long now = now();
        if (now >= activeExpiresAtMillis) return failure("Expired");
        long expiresAt = Math.min(now + Math.max(1L, ttlMillis), activeExpiresAtMillis);
        Request request = new Request(
            requestId,
            active.vaultId,
            purpose,
            active.sourceRevision,
            lockGeneration,
            panelId,
            targetId,
            expiresAt
        );
        requests.put(requestId, request);

        Bundle result = success();
        result.putString("requestId", requestId);
        result.putLong("vaultId", active.vaultId);
        result.putString("purpose", purpose);
        result.putString("sourceRevision", active.sourceRevision);
        result.putLong("lockGeneration", lockGeneration);
        result.putString("panelId", panelId);
        result.putString("targetId", targetId);
        result.putLong("expiresAtMillis", expiresAt);
        return result;
    }

    private Bundle read(Caller caller, Bundle extras) {
        String failure = validateScope(caller, extras);
        if (failure != null) return failure(failure);
        return readEntry(extras).toBundle();
    }

    private Bundle build(Caller caller, Bundle extras) {
        String failure = validateScope(caller, extras);
        if (failure != null) return failure(failure);
        ReadResult read = readEntry(extras);
        if (read.failure != null) return failure(read.failure);

        String pendingToken = UUID.randomUUID().toString();
        Pending pending = new Pending(
            pendingToken,
            extras.getString("requestId"),
            extras.getLong("vaultId", Long.MIN_VALUE),
            extras.getString("entryId")
        );
        pendingResponses.put(pendingToken, pending);

        Bundle result = success();
        result.putString("pendingToken", pendingToken);
        result.putString("requestId", pending.requestId);
        result.putLong("vaultId", pending.vaultId);
        result.putString("entryId", pending.entryId);
        return result;
    }

    private Bundle publish(Caller caller, Bundle extras) {
        String failure = validateScope(caller, extras);
        if (failure != null) return failure(failure);
        String pendingToken = extras.getString("pendingToken");
        Pending pending = pendingResponses.get(pendingToken);
        if (pending == null) return failure("UnknownRequest");

        Bundle readExtras = new Bundle(extras);
        readExtras.putString("requestId", pending.requestId);
        readExtras.putLong("vaultId", pending.vaultId);
        readExtras.putString("entryId", pending.entryId);
        Request request = requests.get(pending.requestId);
        if (request != null) {
            readExtras.putString("purpose", request.purpose);
            readExtras.putString("panelId", request.panelId);
            readExtras.putString("targetId", request.targetId);
        }
        return readEntry(readExtras).toBundle();
    }

    private Bundle complete(Caller caller, Bundle extras) {
        String failure = validateScope(caller, extras);
        if (failure != null) return failure(failure);
        String requestId = extras.getString("requestId");
        Request request = requests.get(requestId);
        if (request == null) return failure("UnknownRequest");
        if (request.terminal != null) return failure(request.terminal);
        request.terminal = "RequestCompleted";
        removePendingFor(requestId);
        return success();
    }

    private Bundle cancel(Caller caller, Bundle extras) {
        String failure = validateScope(caller, extras);
        if (failure != null) return failure(failure);
        String requestId = extras.getString("requestId");
        Request request = requests.get(requestId);
        if (request == null) return failure("UnknownRequest");
        if (request.terminal != null) return failure(request.terminal);
        request.terminal = "RequestCancelled";
        removePendingFor(requestId);
        return success();
    }

    private Bundle finishPanel(Caller caller, Bundle extras) {
        String failure = validateScope(caller, extras);
        if (failure != null) return failure(failure);
        String panelId = extras.getString("panelId");
        Panel current = panel;
        if (current == null || !current.panelId.equals(panelId)) {
            return failure("PanelEnded");
        }
        for (Request request : requests.values()) {
            if (request.panelId.equals(panelId) && request.terminal == null) {
                request.terminal = "PanelEnded";
            }
        }
        removePendingForPanel(panelId);
        panel = null;
        return success();
    }

    private Bundle switchInputTarget(Caller caller, Bundle extras) {
        String failure = validateScope(caller, extras);
        if (failure != null) return failure(failure);
        String panelId = extras.getString("panelId");
        Panel current = panel;
        if (current == null || !current.panelId.equals(panelId)) {
            return failure("PanelEnded");
        }
        String oldTarget = current.targetId;
        String nextTarget = UUID.randomUUID().toString();
        for (Request request : requests.values()) {
            if (request.panelId.equals(panelId) &&
                request.targetId.equals(oldTarget) &&
                request.terminal == null
            ) {
                request.terminal = "InputTargetChanged";
            }
        }
        removePendingForTarget(oldTarget);
        panel = new Panel(current.panelId, nextTarget);

        Bundle result = success();
        result.putString("panelId", panel.panelId);
        result.putString("targetId", nextTarget);
        return result;
    }

    private Bundle lock(Caller caller, Bundle extras) {
        String failure = validateScope(caller, extras);
        if (failure != null) return failure(failure);
        lockInternal();
        Bundle result = success();
        result.putLong("lockGeneration", lockGeneration);
        return result;
    }

    private Bundle write(Caller caller, Bundle extras) {
        String failure = validateScope(caller, extras);
        if (failure != null) return failure(failure);
        String requestId = extras.getString("requestId");
        long vaultId = extras.getLong("vaultId", Long.MIN_VALUE);
        String purpose = extras.getString("purpose");
        String panelId = extras.getString("panelId");
        String targetId = extras.getString("targetId");

        Request request = requests.get(requestId);
        if (request == null) return failure("UnknownRequest");
        if (request.terminal != null) return failure(request.terminal);
        Vault active = activeVault();
        if (active == null) return failure("Locked");
        if (request.vaultId != vaultId || request.vaultId != active.vaultId) {
            return failure("VaultMismatch");
        }
        if (!request.purpose.equals(purpose)) return failure("PurposeMismatch");
        if (request.lockGeneration != lockGeneration) return failure("Locked");
        if (!request.panelId.equals(panelId)) return failure("PanelEnded");
        if (!request.targetId.equals(targetId)) return failure("InputTargetChanged");
        if (!request.sourceRevision.equals(active.sourceRevision)) {
            return failure("SourceChanged");
        }
        long now = now();
        if (now >= request.expiresAtMillis || now >= activeExpiresAtMillis) {
            return failure("Expired");
        }
        if (active.readOnly) return failure("ReadOnly");
        return failure("WriteUnavailable");
    }

    private Bundle simulateSourceChange(Caller caller, Bundle extras) {
        String failure = validateScope(caller, extras);
        if (failure != null) return failure(failure);
        long vaultId = extras.getLong("vaultId", Long.MIN_VALUE);
        String revision = extras.getString("sourceRevision");
        Vault vault = vaults.get(vaultId);
        if (vault == null || revision == null) return failure("InvalidRequest");
        vaults.put(vaultId, vault.withRevision(revision));
        Bundle result = success();
        result.putLong("vaultId", vaultId);
        result.putString("sourceRevision", revision);
        return result;
    }

    private Bundle status(Caller caller, Bundle extras) {
        String failure = validateScope(caller, extras);
        if (failure != null) return failure(failure);
        Bundle result = success();
        result.putInt("providerUid", Process.myUid());
        result.putInt("providerPid", Process.myPid());
        result.putString("providerProcessName", processName());
        result.putLong("lockGeneration", lockGeneration);
        result.putLong("activeVaultId", activeVaultId == null ? Long.MIN_VALUE : activeVaultId);
        result.putInt("requestCount", countActiveRequests());
        result.putInt("pendingCount", pendingResponses.size());
        result.putLong("sourceWriteCount", sourceWriteCount);
        result.putBoolean("panelActive", panel != null);
        result.putString("targetId", panel == null ? null : panel.targetId);
        return result;
    }

    private Bundle storageProbe(Caller caller, Bundle extras) {
        String failure = validateScope(caller, extras);
        if (failure != null) return failure(failure);

        File cacheRoot = new File(getContext().getCacheDir(), "kdx02b-probe");
        File filesRoot = new File(getContext().getFilesDir(), "kdx02b-probe");
        ensureDirectory(cacheRoot);
        ensureDirectory(filesRoot);
        File decoy = new File(cacheRoot, "decoy.txt");
        writeText(decoy, "KDX02B_DECOY_MARKER");

        List<File> files = new ArrayList<>();
        collectFiles(cacheRoot, files);
        collectFiles(filesRoot, files);

        boolean activeMarkerFound = false;
        boolean otherMarkerFound = false;
        boolean decoyMarkerFound = false;
        boolean recoverableMaterialFound = false;
        for (File file : files) {
            byte[] bytes = readAllBytes(file);
            activeMarkerFound |= containsAscii(bytes, "KDX02_ACTIVE_ALPHA") ||
                containsAscii(bytes, "KDX02_ACTIVE_BETA");
            otherMarkerFound |= containsAscii(bytes, "KDX02_OTHER_DB_ENTRY");
            decoyMarkerFound |= containsAscii(bytes, "KDX02B_DECOY_MARKER");
            String name = file.getName().toLowerCase(Locale.US);
            recoverableMaterialFound |= name.endsWith(".kdbx") ||
                name.endsWith(".key") ||
                name.contains("credential") ||
                name.contains("transition") ||
                name.contains("password");
        }

        Bundle result = success();
        result.putInt("filesScanned", files.size());
        result.putBoolean("activeMarkerFound", activeMarkerFound);
        result.putBoolean("otherMarkerFound", otherMarkerFound);
        result.putBoolean("decoyMarkerFound", decoyMarkerFound);
        result.putBoolean("recoverableMaterialFound", recoverableMaterialFound);
        result.putLong("sourceWriteCount", sourceWriteCount);
        result.putBoolean("roomUsed", false);
        result.putString("scope", "cacheDir/kdx02b-probe,filesDir/kdx02b-probe");
        return result;
    }

    private Bundle killProcess(Caller caller, Bundle extras) {
        String failure = validateScope(caller, extras);
        if (failure != null) return failure(failure);
        Thread killer = new Thread(() -> {
            try {
                Thread.sleep(150L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            Process.killProcess(Process.myPid());
        }, "kdx02b-provider-kill");
        killer.start();
        Bundle result = success();
        result.putBoolean("scheduled", true);
        return result;
    }

    private ReadResult readEntry(Bundle extras) {
        String requestId = extras.getString("requestId");
        long vaultId = extras.getLong("vaultId", Long.MIN_VALUE);
        String purpose = extras.getString("purpose");
        String entryId = extras.getString("entryId");
        String panelId = extras.getString("panelId");
        String targetId = extras.getString("targetId");
        if (requestId == null ||
            purpose == null ||
            entryId == null ||
            panelId == null ||
            targetId == null
        ) {
            return ReadResult.failure("InvalidRequest");
        }

        Request request = requests.get(requestId);
        if (request == null) return ReadResult.failure("UnknownRequest");
        if (request.terminal != null) return ReadResult.failure(request.terminal);
        Vault active = activeVault();
        if (active == null) return ReadResult.failure("Locked");
        if (request.vaultId != vaultId || request.vaultId != active.vaultId) {
            return ReadResult.failure("VaultMismatch");
        }
        if (!request.purpose.equals(purpose)) return ReadResult.failure("PurposeMismatch");
        if (request.lockGeneration != lockGeneration) return ReadResult.failure("Locked");
        if (!request.panelId.equals(panelId)) return ReadResult.failure("PanelEnded");
        if (!request.targetId.equals(targetId)) {
            return ReadResult.failure("InputTargetChanged");
        }
        if (!request.sourceRevision.equals(active.sourceRevision)) {
            return ReadResult.failure("SourceChanged");
        }
        long now = now();
        if (now >= request.expiresAtMillis || now >= activeExpiresAtMillis) {
            return ReadResult.failure("Expired");
        }

        Entry entry = active.find(entryId);
        if (entry == null) {
            for (Vault vault : vaults.values()) {
                if (vault.vaultId != active.vaultId && vault.find(entryId) != null) {
                    return ReadResult.failure("CrossVaultRejected");
                }
            }
            return ReadResult.failure("EntryNotFound");
        }
        if (entry.vaultId != active.vaultId) {
            return ReadResult.failure("CrossVaultRejected");
        }
        return ReadResult.success(entry);
    }

    private String validateScope(Caller caller, Bundle extras) {
        String requestNonce = extras.getString("processNonce");
        if (requestNonce == null || !requestNonce.equals(processNonce)) {
            return "ProcessRestarted";
        }
        String requestToken = extras.getString("callerToken");
        if (callerToken == null || !callerToken.equals(requestToken)) {
            return "CallerIdentityRejected";
        }
        if (callerUid == null ||
            callerPid == null ||
            caller.uid != callerUid ||
            caller.pid != callerPid
        ) {
            return "CallerIdentityRejected";
        }
        int expectedCallerUid = extras.getInt("expectedCallerUid", Integer.MIN_VALUE);
        int expectedCallerPid = extras.getInt("expectedCallerPid", Integer.MIN_VALUE);
        int expectedProviderPid = extras.getInt("expectedProviderPid", Integer.MIN_VALUE);
        long expectedLockGeneration = extras.getLong("expectedLockGeneration", Long.MIN_VALUE);
        if (caller.uid != expectedCallerUid) return "CallerUidRejected";
        if (caller.pid != expectedCallerPid) return "CallerPidRejected";
        if (Process.myPid() != expectedProviderPid) return "ProcessIdentityRejected";
        if (expectedLockGeneration != lockGeneration) return "Locked";
        return null;
    }

    private List<Entry> parseEntries(Bundle extras, long vaultId) {
        Parcelable[] rawEntries = extras.getParcelableArray("entries");
        if (rawEntries == null) return null;
        List<Entry> entries = new ArrayList<>();
        for (Parcelable parcelable : rawEntries) {
            if (!(parcelable instanceof Bundle)) return null;
            Entry entry = Entry.fromBundle((Bundle) parcelable);
            if (entry == null || entry.vaultId != vaultId) return null;
            entries.add(entry);
        }
        return entries;
    }

    private void lockInternal() {
        lockGeneration += 1;
        for (Request request : requests.values()) {
            if (request.terminal == null) request.terminal = "Locked";
        }
        pendingResponses.clear();
        activeVaultId = null;
        activeExpiresAtMillis = 0L;
        panel = null;
    }

    private Vault activeVault() {
        return activeVaultId == null ? null : vaults.get(activeVaultId);
    }

    private int countActiveRequests() {
        int count = 0;
        for (Request request : requests.values()) {
            if (request.terminal == null) count += 1;
        }
        return count;
    }

    private void removePendingFor(String requestId) {
        pendingResponses.entrySet().removeIf(entry -> entry.getValue().requestId.equals(requestId));
    }

    private void removePendingForPanel(String panelId) {
        pendingResponses.entrySet().removeIf(entry -> {
            Request request = requests.get(entry.getValue().requestId);
            return request != null && request.panelId.equals(panelId);
        });
    }

    private void removePendingForTarget(String targetId) {
        pendingResponses.entrySet().removeIf(entry -> {
            Request request = requests.get(entry.getValue().requestId);
            return request != null && request.targetId.equals(targetId);
        });
    }

    private long now() {
        return SystemClock.elapsedRealtime();
    }

    private String processName() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return Application.getProcessName();
        }
        return getContext().getPackageName() + ":kdx02b_vault";
    }

    private static Bundle success() {
        Bundle result = new Bundle();
        result.putBoolean("ok", true);
        return result;
    }

    private static Bundle failure(String code) {
        Bundle result = new Bundle();
        result.putBoolean("ok", false);
        result.putString("failure", code);
        return result;
    }

    private static void ensureDirectory(File directory) {
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IllegalStateException("Unable to create KDX-02-B probe directory");
        }
    }

    private static void writeText(File file, String text) {
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException error) {
            throw new IllegalStateException("Unable to write KDX-02-B probe marker", error);
        }
    }

    private static void collectFiles(File directory, List<File> files) {
        File[] children = directory.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) {
                collectFiles(child, files);
            } else if (child.isFile()) {
                files.add(child);
            }
        }
    }

    private static byte[] readAllBytes(File file) {
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream output = new ByteArrayOutputStream()
        ) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        } catch (IOException error) {
            throw new IllegalStateException("Unable to read KDX-02-B probe file", error);
        }
    }

    private static boolean containsAscii(byte[] bytes, String text) {
        byte[] needle = text.getBytes(StandardCharsets.US_ASCII);
        if (needle.length == 0 || bytes.length < needle.length) return false;
        for (int start = 0; start <= bytes.length - needle.length; start++) {
            boolean matches = true;
            for (int offset = 0; offset < needle.length; offset++) {
                if (bytes[start + offset] != needle[offset]) {
                    matches = false;
                    break;
                }
            }
            if (matches) return true;
        }
        return false;
    }

    @Override
    public String getType(Uri uri) {
        return "application/octet-stream";
    }

    @Override
    public Cursor query(
        Uri uri,
        String[] projection,
        String selection,
        String[] selectionArgs,
        String sortOrder
    ) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int update(
        Uri uri,
        ContentValues values,
        String selection,
        String[] selectionArgs
    ) {
        return 0;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    private static final class Caller {
        final int uid;
        final int pid;

        Caller(int uid, int pid) {
            this.uid = uid;
            this.pid = pid;
        }
    }

    private static final class Vault {
        final long vaultId;
        final String sourceRevision;
        final boolean readOnly;
        final List<Entry> entries;

        Vault(long vaultId, String sourceRevision, boolean readOnly, List<Entry> entries) {
            this.vaultId = vaultId;
            this.sourceRevision = sourceRevision;
            this.readOnly = readOnly;
            this.entries = new ArrayList<>(entries);
        }

        Vault withRevision(String revision) {
            return new Vault(vaultId, revision, readOnly, entries);
        }

        Entry find(String entryId) {
            for (Entry entry : entries) {
                if (entry.entryId.equals(entryId)) return entry;
            }
            return null;
        }
    }

    private static final class Entry {
        final long vaultId;
        final String entryId;
        final String title;
        final String userName;
        final String password;
        final String marker;

        Entry(
            long vaultId,
            String entryId,
            String title,
            String userName,
            String password,
            String marker
        ) {
            this.vaultId = vaultId;
            this.entryId = entryId;
            this.title = title;
            this.userName = userName;
            this.password = password;
            this.marker = marker;
        }

        static Entry fromBundle(Bundle bundle) {
            long vaultId = bundle.getLong("vaultId", Long.MIN_VALUE);
            String entryId = bundle.getString("entryId");
            String title = bundle.getString("title");
            String userName = bundle.getString("userName");
            String password = bundle.getString("password");
            String marker = bundle.getString("marker");
            if (vaultId == Long.MIN_VALUE ||
                entryId == null ||
                title == null ||
                userName == null ||
                password == null ||
                marker == null
            ) {
                return null;
            }
            return new Entry(vaultId, entryId, title, userName, password, marker);
        }
    }

    private static final class Request {
        final String requestId;
        final long vaultId;
        final String purpose;
        final String sourceRevision;
        final long lockGeneration;
        final String panelId;
        final String targetId;
        final long expiresAtMillis;
        String terminal;

        Request(
            String requestId,
            long vaultId,
            String purpose,
            String sourceRevision,
            long lockGeneration,
            String panelId,
            String targetId,
            long expiresAtMillis
        ) {
            this.requestId = requestId;
            this.vaultId = vaultId;
            this.purpose = purpose;
            this.sourceRevision = sourceRevision;
            this.lockGeneration = lockGeneration;
            this.panelId = panelId;
            this.targetId = targetId;
            this.expiresAtMillis = expiresAtMillis;
        }
    }

    private static final class Pending {
        final String pendingToken;
        final String requestId;
        final long vaultId;
        final String entryId;

        Pending(String pendingToken, String requestId, long vaultId, String entryId) {
            this.pendingToken = pendingToken;
            this.requestId = requestId;
            this.vaultId = vaultId;
            this.entryId = entryId;
        }
    }

    private static final class Panel {
        final String panelId;
        final String targetId;

        Panel(String panelId, String targetId) {
            this.panelId = panelId;
            this.targetId = targetId;
        }
    }

    private static final class ReadResult {
        final String failure;
        final Entry entry;

        private ReadResult(String failure, Entry entry) {
            this.failure = failure;
            this.entry = entry;
        }

        static ReadResult success(Entry entry) {
            return new ReadResult(null, entry);
        }

        static ReadResult failure(String failure) {
            return new ReadResult(failure, null);
        }

        Bundle toBundle() {
            if (failure != null) return Kdx02bTestVaultProvider.failure(failure);
            Bundle result = Kdx02bTestVaultProvider.success();
            result.putLong("vaultId", entry.vaultId);
            result.putString("entryId", entry.entryId);
            result.putString("title", entry.title);
            result.putString("userName", entry.userName);
            result.putString("password", entry.password);
            result.putString("marker", entry.marker);
            return result;
        }
    }
}
