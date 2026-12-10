package takagi.ru.monica.keepass.kdx03a;

import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

/**
 * KDX-03-A test-only independent-process commit fixture.
 *
 * <p>It lives only in the androidTest APK and never enters the production
 * manifest. The instrumentation process owns KDBX encoding/decoding; this
 * process owns the durable file protocol so that a real
 * {@link Process#killProcess(int)} can be observed across a Binder boundary.
 *
 * <p>It is deliberately written in Java without Kotlin or app-class
 * dependencies: a test APK provider process runs with only the test APK on its
 * classpath, so Kotlin runtime classes and production helpers are unavailable.
 * It is a fixture, not a production writer.
 */
public final class Kdx03aCommitTestProvider extends ContentProvider {
    public static final String AUTHORITY = "takagi.ru.monica.test.kdx03a.commit";

    private static final String TARGET_PACKAGE = "takagi.ru.monica";
    private static final String FIXTURE_DIR = "kdx03a";
    private static final String SOURCE_FILE = "source.kdbx";
    private static final String LEDGER_FILE = "ledger.properties";
    private static final String PROJECTION_FILE = "projection.properties";
    private static final String COMMITTED_FILE = "committed.properties";
    private static final String CANDIDATES_DIR = "candidates";
    private static final String RECOVERY_DIR = "recovery";

    private volatile boolean locked;

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        requireSameSignatureCaller();
        Bundle safeExtras = extras == null ? new Bundle() : new Bundle(extras);
        switch (method) {
            case "hello":
                return hello();
            case "reset":
                return reset(safeExtras);
            case "commit":
                return commit(safeExtras);
            case "recover":
                return recover();
            case "status":
                return status();
            case "lock":
                return lock();
            case "replace-source-external":
                return replaceSourceExternal(safeExtras);
            case "restore":
                return restore(safeExtras);
            case "storage-probe":
                return storageProbe(safeExtras);
            case "kill-process":
                Process.killProcess(Process.myPid());
                throw new IllegalStateException("process kill returned unexpectedly");
            default:
                return failure("UnsupportedMethod");
        }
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
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }

    private void requireSameSignatureCaller() {
        int uid = Binder.getCallingUid();
        PackageManager packageManager = getContext().getPackageManager();
        if (packageManager.checkSignatures(uid, Process.myUid()) != PackageManager.SIGNATURE_MATCH) {
            throw new SecurityException("KDX-03-A test provider requires a same-signature caller");
        }
        String[] packages = packageManager.getPackagesForUid(uid);
        boolean allowed = false;
        if (packages != null) {
            for (String packageName : packages) {
                if (TARGET_PACKAGE.equals(packageName)
                    || getContext().getPackageName().equals(packageName)) {
                    allowed = true;
                    break;
                }
            }
        }
        if (!allowed) {
            throw new SecurityException("Unexpected KDX-03-A test caller package");
        }
    }

    private Bundle hello() {
        Bundle result = success();
        result.putInt("providerUid", Process.myUid());
        result.putInt("providerPid", Process.myPid());
        result.putString("providerProcessName", processName());
        result.putString("root", rootDir().getAbsolutePath());
        return result;
    }

    private Bundle reset(Bundle extras) {
        byte[] fixture = extras.getByteArray("fixtureBytes");
        if (fixture == null) return failure("MissingFixture");
        File root = rootDir();
        deleteTree(root);
        ensureDirectory(root);
        ensureDirectory(candidatesDir());
        ensureDirectory(recoveryDir());
        writeSynced(sourceFile(), fixture);
        deleteIfExists(ledgerFile());
        deleteIfExists(projectionFile());
        deleteIfExists(committedFile());
        locked = false;
        return status();
    }

    private Bundle commit(Bundle extras) {
        if (locked) {
            Bundle result = success();
            result.putString("outcome", "locked");
            result.putString("stage", "PREPARE");
            Revision current = sourceRevisionOrNull();
            if (current != null) result.putString("revision", current.sha256);
            return result;
        }

        CommitRequest request = CommitRequest.from(extras);
        if (request == null) return failure("InvalidRequest");

        Properties committed = readProperties(committedFile());
        String existing = committed.getProperty(request.entryUuid);
        if (existing != null) {
            if (existing.equals(markerDigest(request.marker))) {
                Bundle result = success();
                result.putString("outcome", "already_committed");
                Revision current = sourceRevisionOrNull();
                if (current != null) result.putString("revision", current.sha256);
                return result;
            }
            Bundle result = failure("conflict");
            result.putString("expected", markerDigest(request.marker));
            result.putString("actual", existing);
            return result;
        }

        boolean sourceCommitted = false;
        boolean projectionApplied = false;
        Ledger ledger = null;
        Stage stage = Stage.PREPARE;

        try {
            injectFault(request.fault, stage, Boundary.BEFORE, sourceCommitted);

            byte[] sourceBytes = readAllBytes(sourceFile());
            Revision baseRevision = revisionOf(sourceBytes);
            ledger = new Ledger(
                request.transactionId,
                request.entryUuid,
                request.marker,
                baseRevision,
                null,
                LedgerState.PREPARED,
                null,
                null,
                null
            );
            writeLedger(ledger);
            injectFault(request.fault, stage, Boundary.AFTER, sourceCommitted);

            stage = Stage.CANDIDATE_CREATE;
            injectFault(request.fault, stage, Boundary.BEFORE, sourceCommitted);
            Revision candidateRevision = revisionOf(request.candidateBytes);
            if (!candidateRevision.sha256.equals(request.expectedCandidateHash)) {
                return failure("candidate_hash_mismatch");
            }
            File candidate = candidateFile(request.transactionId);
            File candidateTemp = new File(candidate.getParentFile(), candidate.getName() + ".tmp");
            writeSynced(candidateTemp, request.candidateBytes);
            moveAtomic(candidateTemp, candidate);
            ledger = ledger.withCandidate(candidateRevision, relative(candidate));
            writeLedger(ledger);
            injectFault(request.fault, stage, Boundary.AFTER, sourceCommitted);

            stage = Stage.CANDIDATE_VERIFY;
            injectFault(request.fault, stage, Boundary.BEFORE, sourceCommitted);
            if (!revisionOf(readAllBytes(candidate)).equals(candidateRevision)) {
                return failure("candidate_changed");
            }
            ledger = ledger.withState(LedgerState.VERIFIED);
            writeLedger(ledger);
            injectFault(request.fault, stage, Boundary.AFTER, sourceCommitted);

            stage = Stage.INTENT;
            injectFault(request.fault, stage, Boundary.BEFORE, sourceCommitted);
            File recovery = recoveryFile(request.transactionId);
            writeSynced(recovery, sourceBytes);
            if (!revisionOf(readAllBytes(recovery)).equals(baseRevision)) {
                return failure("recovery_mismatch");
            }
            ledger = ledger.withRecovery(relative(recovery));
            writeLedger(ledger);
            injectFault(request.fault, stage, Boundary.AFTER, sourceCommitted);

            stage = Stage.SOURCE_PERSIST;
            injectFault(request.fault, stage, Boundary.BEFORE, sourceCommitted);
            File sourceTemp = new File(candidatesDir(), "source-" + request.transactionId + ".tmp");
            ledger = ledger.withSourceTemp(relative(sourceTemp));
            writeLedger(ledger);
            writeSynced(sourceTemp, request.candidateBytes);
            moveAtomic(sourceTemp, sourceFile());
            sourceCommitted = true;
            if (!revisionOf(readAllBytes(sourceFile())).equals(candidateRevision)) {
                return failure("source_mismatch");
            }
            injectFault(request.fault, stage, Boundary.AFTER, sourceCommitted);

            ledger = ledger.withState(LedgerState.DURABLE).withSourceTemp(null);
            writeLedger(ledger);

            stage = Stage.PROJECTION;
            injectFault(request.fault, stage, Boundary.BEFORE, sourceCommitted);
            applyProjection(request.entryUuid, request.marker);
            projectionApplied = true;
            ledger = ledger.withState(LedgerState.APPLIED);
            writeLedger(ledger);
            injectFault(request.fault, stage, Boundary.AFTER, sourceCommitted);

            cleanupAfterSuccessfulCommit(ledger);
            Bundle result = success();
            result.putString("outcome", "committed");
            result.putString("revision", candidateRevision.sha256);
            return result;
        } catch (LockSignal signal) {
            if (projectionApplied) {
                Bundle result = success();
                result.putString("outcome", "committed");
                Revision current = sourceRevisionOrNull();
                if (current != null) result.putString("revision", current.sha256);
                result.putBoolean("locked", true);
                return result;
            }
            if (sourceCommitted) {
                return durableNeedsRecovery(request, ledger, signal.stage, true);
            }
            abortBeforeCommit(ledger);
            Bundle result = success();
            result.putString("outcome", "locked");
            result.putString("stage", signal.stage.name());
            Revision current = sourceRevisionOrNull();
            if (current != null) result.putString("revision", current.sha256);
            return result;
        } catch (CancelledSignal signal) {
            Bundle result = failure("cancelled");
            result.putString("stage", signal.stage.name());
            Revision current = sourceRevisionOrNull();
            if (current != null) result.putString("revision", current.sha256);
            return result;
        } catch (ProcessDeathScheduled signal) {
            Bundle result = success();
            result.putString("outcome", "death_scheduled");
            result.putString("stage", signal.stage.name());
            Revision current = sourceRevisionOrNull();
            if (current != null) result.putString("revision", current.sha256);
            return result;
        } catch (Throwable error) {
            if (projectionApplied) {
                Bundle result = success();
                result.putString("outcome", "committed");
                Revision current = sourceRevisionOrNull();
                if (current != null) result.putString("revision", current.sha256);
                return result;
            }
            if (sourceCommitted) {
                return durableNeedsRecovery(request, ledger, stage, false);
            }
            abortBeforeCommit(ledger);
            Bundle result = failure("aborted");
            result.putString("stage", stage.name());
            String message = error.getMessage();
            result.putString(
                "reason",
                message == null ? error.getClass().getSimpleName() : message
            );
            return result;
        }
    }

    private Bundle recover() {
        Ledger ledger = readLedger();
        if (ledger == null) {
            Bundle result = success();
            result.putString("outcome", "no_recovery");
            return result;
        }
        switch (ledger.state) {
            case APPLIED: {
                if (!locked) cleanupAfterSuccessfulCommit(ledger);
                Bundle result = success();
                result.putString("outcome", "already_applied");
                Revision revision = ledger.candidateRevision != null
                    ? ledger.candidateRevision
                    : ledger.baseRevision;
                result.putString("revision", revision.sha256);
                result.putBoolean("cleaned", !locked);
                return result;
            }
            case ABORTED: {
                cleanupAfterAbort(ledger);
                Bundle result = success();
                result.putString("outcome", "aborted");
                result.putString("revision", ledger.baseRevision.sha256);
                return result;
            }
            case CONFLICT: {
                Bundle result = success();
                result.putString("outcome", "conflict");
                Revision expected = ledger.candidateRevision != null
                    ? ledger.candidateRevision
                    : ledger.baseRevision;
                result.putString("expected", expected.sha256);
                Revision current = sourceRevisionOrNull();
                if (current != null) result.putString("actual", current.sha256);
                result.putBoolean("retained", true);
                return result;
            }
            case RESTORED: {
                Bundle result = success();
                result.putString("outcome", "aborted");
                result.putString("revision", ledger.baseRevision.sha256);
                return result;
            }
            default:
                return recoverPending(ledger);
        }
    }

    private Bundle recoverPending(Ledger ledger) {
        Revision current = sourceRevisionOrNull();
        if (current == null) {
            Bundle result = success();
            result.putString("outcome", "conflict");
            result.putBoolean("retained", true);
            return result;
        }
        Revision candidate = ledger.candidateRevision;
        if (candidate == null) {
            if (current.equals(ledger.baseRevision)) {
                writeLedger(ledger.withState(LedgerState.ABORTED));
                cleanupAfterAbort(ledger);
                Bundle result = success();
                result.putString("outcome", "aborted");
                result.putString("revision", ledger.baseRevision.sha256);
                return result;
            }
            writeLedger(ledger.withState(LedgerState.CONFLICT));
            Bundle result = success();
            result.putString("outcome", "conflict");
            result.putString("expected", ledger.baseRevision.sha256);
            result.putString("actual", current.sha256);
            result.putBoolean("retained", true);
            return result;
        }

        if (current.equals(ledger.baseRevision)) {
            writeLedger(ledger.withState(LedgerState.ABORTED));
            cleanupAfterAbort(ledger);
            Bundle result = success();
            result.putString("outcome", "aborted");
            result.putString("revision", ledger.baseRevision.sha256);
            return result;
        }
        if (current.equals(candidate)) {
            Ledger durable = ledger.withState(LedgerState.DURABLE);
            writeLedger(durable);
            try {
                applyProjection(ledger.entryUuid, ledger.marker);
            } catch (IOException error) {
                return failure("projection_failed");
            }
            writeLedger(durable.withState(LedgerState.APPLIED));
            if (!locked) cleanupAfterSuccessfulCommit(durable);
            Bundle result = success();
            result.putString("outcome", "durable");
            result.putString("revision", candidate.sha256);
            result.putBoolean("projectionApplied", true);
            result.putBoolean("cleaned", !locked);
            return result;
        }
        writeLedger(ledger.withState(LedgerState.CONFLICT));
        Bundle result = success();
        result.putString("outcome", "conflict");
        result.putString("expected", candidate.sha256);
        result.putString("actual", current.sha256);
        result.putBoolean("retained", true);
        return result;
    }

    private Bundle durableNeedsRecovery(
        CommitRequest request,
        Ledger ledger,
        Stage stage,
        boolean lockedNow
    ) {
        Ledger durable = null;
        if (ledger != null) {
            durable = ledger.withState(LedgerState.DURABLE);
            writeLedger(durable);
        }
        Revision current = sourceRevisionOrNull();
        Bundle result = success();
        result.putString("outcome", "durable");
        result.putString("transactionId", request.transactionId);
        result.putString("stage", stage.name());
        if (current != null) {
            result.putString("revision", current.sha256);
        } else if (durable != null && durable.candidateRevision != null) {
            result.putString("revision", durable.candidateRevision.sha256);
        }
        result.putBoolean("projectionPending", true);
        result.putBoolean("recoveryRetained", durable != null && durable.recoveryFile != null);
        result.putBoolean("candidateRetained", durable != null && durable.candidateFile != null);
        result.putBoolean("locked", lockedNow);
        return result;
    }

    private Bundle lock() {
        locked = true;
        Bundle result = success();
        result.putBoolean("locked", true);
        result.putInt("providerPid", Process.myPid());
        return result;
    }

    private Bundle replaceSourceExternal(Bundle extras) {
        byte[] bytes = extras.getByteArray("sourceBytes");
        String expectedRevision = extras.getString("expectedRevision");
        if (bytes == null || expectedRevision == null) return failure("InvalidRequest");
        Revision current = sourceRevisionOrNull();
        if (current == null) return failure("MissingSource");
        if (!current.sha256.equals(expectedRevision)) {
            Bundle result = failure("SourceChanged");
            result.putString("actual", current.sha256);
            return result;
        }
        File temporary = new File(candidatesDir(), "external-" + UUID.randomUUID() + ".tmp");
        writeSynced(temporary, bytes);
        moveAtomic(temporary, sourceFile());
        Bundle result = success();
        result.putString("revision", revisionOf(bytes).sha256);
        return result;
    }

    private Bundle restore(Bundle extras) {
        if (!extras.getBoolean("authorized", false)) return failure("permission_denied");
        if (locked) return failure("locked");
        String transactionId = extras.getString("transactionId");
        if (transactionId == null) return failure("InvalidRequest");
        Ledger ledger = readLedger();
        if (ledger == null || !ledger.transactionId.equals(transactionId)) {
            return failure("missing_recovery");
        }
        if (ledger.recoveryFile == null) return failure("missing_recovery");
        File recovery = new File(rootDir(), ledger.recoveryFile);
        if (!recovery.isFile()) return failure("missing_recovery");
        byte[] recoveryBytes = readAllBytes(recovery);
        if (!revisionOf(recoveryBytes).equals(ledger.baseRevision)) {
            return failure("corrupt_recovery");
        }
        File temporary = new File(candidatesDir(), "restore-" + ledger.transactionId + ".tmp");
        writeSynced(temporary, recoveryBytes);
        moveAtomic(temporary, sourceFile());
        writeLedger(ledger.withState(LedgerState.RESTORED));
        Bundle result = success();
        result.putString("outcome", "restored");
        result.putString("revision", ledger.baseRevision.sha256);
        return result;
    }

    private Bundle status() {
        Bundle result = success();
        result.putInt("providerPid", Process.myPid());
        result.putString("providerProcessName", processName());
        File source = sourceFile();
        if (source.isFile()) {
            byte[] bytes = readAllBytes(source);
            result.putByteArray("sourceBytes", bytes);
            result.putString("sourceRevision", revisionOf(bytes).sha256);
        }
        Properties projection = readProperties(projectionFile());
        result.putString("projection", toLines(projection));
        result.putString("committed", toLines(readProperties(committedFile())));
        List<File> files = ownedFiles();
        String[] names = new String[files.size()];
        for (int index = 0; index < files.size(); index++) {
            names[index] = relative(files.get(index));
        }
        result.putStringArray("files", names);
        result.putBoolean("locked", locked);
        return result;
    }

    private Bundle storageProbe(Bundle extras) {
        String[] markers = extras.getStringArray("markers");
        String decoyMarker = extras.getString("decoyMarker");
        List<String> markerList = markers == null
            ? Collections.<String>emptyList()
            : Arrays.asList(markers);
        if (decoyMarker != null) {
            writeSynced(new File(rootDir(), "decoy.txt"), decoyMarker.getBytes(StandardCharsets.UTF_8));
        }
        List<File> files = ownedFiles();
        List<String> hits = new ArrayList<>();
        for (File file : files) {
            byte[] bytes = readAllBytes(file);
            List<String> found = new ArrayList<>();
            for (String marker : markerList) {
                if (containsAscii(bytes, marker)) found.add(marker);
            }
            if (!found.isEmpty()) {
                hits.add(relative(file) + "=" + join(found, ","));
            }
        }
        Bundle result = success();
        result.putStringArray("markerFiles", hits.toArray(new String[0]));
        result.putInt("filesScanned", files.size());
        return result;
    }

    private void applyProjection(String entryUuid, String marker) throws IOException {
        Properties projection = readProperties(projectionFile());
        String existing = projection.getProperty(entryUuid);
        if (existing != null && !existing.equals(marker)) {
            throw new IOException("projection conflict for entry " + entryUuid);
        }
        if (existing != null) return;
        projection.setProperty(entryUuid, marker);
        writePropertiesAtomic(projectionFile(), projection);
        Properties committed = readProperties(committedFile());
        committed.setProperty(entryUuid, markerDigest(marker));
        writePropertiesAtomic(committedFile(), committed);
    }

    private void abortBeforeCommit(Ledger ledger) {
        if (ledger != null) {
            writeLedger(ledger.withState(LedgerState.ABORTED));
            cleanupAfterAbort(ledger);
        }
    }

    private void cleanupAfterSuccessfulCommit(Ledger ledger) {
        if (ledger.candidateFile != null) deleteIfExists(new File(rootDir(), ledger.candidateFile));
        if (ledger.recoveryFile != null) deleteIfExists(new File(rootDir(), ledger.recoveryFile));
        if (ledger.sourceTempFile != null) deleteIfExists(new File(rootDir(), ledger.sourceTempFile));
    }

    private void cleanupAfterAbort(Ledger ledger) {
        if (ledger.candidateFile != null) deleteIfExists(new File(rootDir(), ledger.candidateFile));
        if (ledger.recoveryFile != null) deleteIfExists(new File(rootDir(), ledger.recoveryFile));
        if (ledger.sourceTempFile != null) deleteIfExists(new File(rootDir(), ledger.sourceTempFile));
        File candidate = candidateFile(ledger.transactionId);
        deleteIfExists(candidate);
        deleteIfExists(new File(candidate.getParentFile(), candidate.getName() + ".tmp"));
        deleteIfExists(new File(candidatesDir(), "source-" + ledger.transactionId + ".tmp"));
    }

    private void injectFault(Fault fault, Stage stage, Boundary boundary, boolean sourceCommitted)
        throws IOException {
        if (fault == null || fault.stage != stage || fault.boundary != boundary) return;
        switch (fault.mode) {
            case LOCK:
                locked = true;
                throw new LockSignal(stage);
            case CANCEL:
                throw new CancelledSignal(stage);
            case PROCESS_DEATH:
                Thread killer = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Thread.sleep(150L);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                        Process.killProcess(Process.myPid());
                    }
                }, "kdx03a-provider-kill");
                killer.start();
                throw new ProcessDeathScheduled(stage);
            case FAIL:
            default:
                throw new IOException(
                    "injected failure at " + stage + "/" + boundary
                        + " (sourceCommitted=" + sourceCommitted + ")"
                );
        }
    }

    private void writeLedger(Ledger ledger) {
        Properties properties = new Properties();
        properties.setProperty("transactionId", ledger.transactionId);
        properties.setProperty("entryUuid", ledger.entryUuid);
        properties.setProperty(
            "markerB64",
            Base64.encodeToString(ledger.marker.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP)
        );
        properties.setProperty("baseHash", ledger.baseRevision.sha256);
        properties.setProperty("baseSize", Long.toString(ledger.baseRevision.sizeBytes));
        if (ledger.candidateRevision != null) {
            properties.setProperty("candidateHash", ledger.candidateRevision.sha256);
            properties.setProperty(
                "candidateSize",
                Long.toString(ledger.candidateRevision.sizeBytes)
            );
        }
        properties.setProperty("state", ledger.state.name());
        properties.setProperty("candidateFile", ledger.candidateFile == null ? "" : ledger.candidateFile);
        properties.setProperty("recoveryFile", ledger.recoveryFile == null ? "" : ledger.recoveryFile);
        properties.setProperty(
            "sourceTempFile",
            ledger.sourceTempFile == null ? "" : ledger.sourceTempFile
        );
        writePropertiesAtomic(ledgerFile(), properties);
    }

    private Ledger readLedger() {
        Properties properties = readProperties(ledgerFile());
        if (properties.isEmpty()) return null;
        try {
            String candidateHash = properties.getProperty("candidateHash", "");
            Revision candidate = candidateHash.isEmpty()
                ? null
                : new Revision(
                    candidateHash,
                    Long.parseLong(properties.getProperty("candidateSize", "0"))
                );
            return new Ledger(
                properties.getProperty("transactionId"),
                properties.getProperty("entryUuid"),
                new String(
                    Base64.decode(properties.getProperty("markerB64", ""), Base64.NO_WRAP),
                    StandardCharsets.UTF_8
                ),
                new Revision(
                    properties.getProperty("baseHash"),
                    Long.parseLong(properties.getProperty("baseSize", "0"))
                ),
                candidate,
                LedgerState.valueOf(properties.getProperty("state")),
                emptyToNull(properties.getProperty("candidateFile")),
                emptyToNull(properties.getProperty("recoveryFile")),
                emptyToNull(properties.getProperty("sourceTempFile"))
            );
        } catch (RuntimeException error) {
            return null;
        }
    }

    private Properties readProperties(File file) {
        Properties properties = new Properties();
        if (!file.isFile()) return properties;
        try (FileInputStream input = new FileInputStream(file)) {
            properties.load(input);
        } catch (IOException ignored) {
            return new Properties();
        }
        return properties;
    }

    private void writePropertiesAtomic(File file, Properties properties) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try {
            properties.store(buffer, "KDX-03-A test-only state");
        } catch (IOException error) {
            throw new IllegalStateException("unable to serialize KDX-03-A state", error);
        }
        File temporary = new File(file.getParentFile(), file.getName() + ".tmp");
        writeSynced(temporary, buffer.toByteArray());
        moveAtomic(temporary, file);
    }

    private List<File> ownedFiles() {
        List<File> files = new ArrayList<>();
        collectFiles(rootDir(), files);
        Collections.sort(files, new Comparator<File>() {
            @Override
            public int compare(File left, File right) {
                return relative(left).compareTo(relative(right));
            }
        });
        return files;
    }

    private void writeSynced(File file, byte[] bytes) {
        File parent = file.getParentFile();
        ensureDirectory(parent);
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(bytes);
            output.flush();
            output.getFD().sync();
        } catch (IOException error) {
            throw new IllegalStateException("unable to write " + file, error);
        }
    }

    private void moveAtomic(File source, File destination) {
        try {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            );
        } catch (AtomicMoveNotSupportedException unsupported) {
            throw new IllegalStateException("atomic replacement is required for KDX-03-A", unsupported);
        } catch (IOException error) {
            throw new IllegalStateException("unable to replace " + destination, error);
        }
    }

    private Revision revisionOf(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder builder = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                builder.append(String.format("%02x", value & 0xff));
            }
            return new Revision(builder.toString(), bytes.length);
        } catch (Exception error) {
            throw new IllegalStateException("unable to hash KDX-03-A bytes", error);
        }
    }

    private String markerDigest(String marker) {
        return revisionOf(marker.getBytes(StandardCharsets.UTF_8)).sha256;
    }

    private Revision sourceRevisionOrNull() {
        File source = sourceFile();
        if (!source.isFile()) return null;
        return revisionOf(readAllBytes(source));
    }

    private File rootDir() {
        return new File(getContext().getFilesDir(), FIXTURE_DIR);
    }

    private File candidatesDir() {
        return new File(rootDir(), CANDIDATES_DIR);
    }

    private File recoveryDir() {
        return new File(rootDir(), RECOVERY_DIR);
    }

    private File sourceFile() {
        return new File(rootDir(), SOURCE_FILE);
    }

    private File ledgerFile() {
        return new File(rootDir(), LEDGER_FILE);
    }

    private File projectionFile() {
        return new File(rootDir(), PROJECTION_FILE);
    }

    private File committedFile() {
        return new File(rootDir(), COMMITTED_FILE);
    }

    private File candidateFile(String transactionId) {
        return new File(candidatesDir(), "candidate-" + transactionId + ".kdbx");
    }

    private File recoveryFile(String transactionId) {
        return new File(recoveryDir(), "recovery-" + transactionId + "-base.kdbx");
    }

    private String relative(File file) {
        return rootDir().toPath().relativize(file.toPath()).toString();
    }

    private static void ensureDirectory(File directory) {
        if (directory != null && !directory.isDirectory() && !directory.mkdirs()) {
            throw new IllegalStateException("unable to create " + directory);
        }
    }

    private static void deleteIfExists(File file) {
        try {
            Files.deleteIfExists(file.toPath());
        } catch (IOException ignored) {
            // best effort for a test fixture
        }
    }

    private static void deleteTree(File file) {
        if (!file.exists()) return;
        List<File> children = new ArrayList<>();
        collectAll(file, children);
        Collections.sort(children, new Comparator<File>() {
            @Override
            public int compare(File left, File right) {
                return right.getPath().length() - left.getPath().length();
            }
        });
        for (File child : children) {
            deleteIfExists(child);
        }
    }

    private static void collectAll(File file, List<File> files) {
        files.add(file);
        File[] children = file.listFiles();
        if (children == null) return;
        for (File child : children) {
            collectAll(child, files);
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
        try (FileInputStream input = new FileInputStream(file)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        } catch (IOException error) {
            throw new IllegalStateException("unable to read " + file, error);
        }
    }

    private static boolean containsAscii(byte[] bytes, String marker) {
        byte[] needle = marker.getBytes(StandardCharsets.UTF_8);
        if (needle.length == 0 || needle.length > bytes.length) return false;
        for (int start = 0; start <= bytes.length - needle.length; start++) {
            boolean matches = true;
            for (int index = 0; index < needle.length; index++) {
                if (bytes[start + index] != needle[index]) {
                    matches = false;
                    break;
                }
            }
            if (matches) return true;
        }
        return false;
    }

    private static String toLines(Properties properties) {
        List<String> lines = new ArrayList<>();
        for (String name : properties.stringPropertyNames()) {
            lines.add(name + "=" + properties.getProperty(name));
        }
        Collections.sort(lines);
        return join(lines, "\n");
    }

    private static String join(List<String> values, String separator) {
        StringBuilder builder = new StringBuilder();
        for (int index = 0; index < values.size(); index++) {
            if (index > 0) builder.append(separator);
            builder.append(values.get(index));
        }
        return builder.toString();
    }

    private static String emptyToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    private String processName() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return Application.getProcessName();
        }
        return getContext().getPackageName() + ":kdx03a_commit";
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

    private static final class Revision {
        final String sha256;
        final long sizeBytes;

        Revision(String sha256, long sizeBytes) {
            this.sha256 = sha256;
            this.sizeBytes = sizeBytes;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Revision)) return false;
            Revision revision = (Revision) other;
            return sizeBytes == revision.sizeBytes && sha256.equals(revision.sha256);
        }

        @Override
        public int hashCode() {
            return sha256.hashCode() * 31 + (int) (sizeBytes ^ (sizeBytes >>> 32));
        }
    }

    private enum LedgerState {
        PREPARED,
        CANDIDATE_READY,
        VERIFIED,
        INTENT,
        DURABLE,
        APPLIED,
        ABORTED,
        CONFLICT,
        RESTORED,
    }

    private enum Stage {
        PREPARE,
        CANDIDATE_CREATE,
        CANDIDATE_VERIFY,
        INTENT,
        SOURCE_PERSIST,
        PROJECTION,
    }

    private enum Boundary {
        BEFORE,
        AFTER,
    }

    private enum FaultMode {
        LOCK,
        CANCEL,
        PROCESS_DEATH,
        FAIL,
    }

    private static final class Fault {
        final Stage stage;
        final FaultMode mode;
        final Boundary boundary;

        Fault(Stage stage, FaultMode mode, Boundary boundary) {
            this.stage = stage;
            this.mode = mode;
            this.boundary = boundary;
        }
    }

    private static final class CommitRequest {
        final String transactionId;
        final String entryUuid;
        final String marker;
        final byte[] candidateBytes;
        final String expectedCandidateHash;
        final Fault fault;

        CommitRequest(
            String transactionId,
            String entryUuid,
            String marker,
            byte[] candidateBytes,
            String expectedCandidateHash,
            Fault fault
        ) {
            this.transactionId = transactionId;
            this.entryUuid = entryUuid;
            this.marker = marker;
            this.candidateBytes = candidateBytes;
            this.expectedCandidateHash = expectedCandidateHash;
            this.fault = fault;
        }

        static CommitRequest from(Bundle extras) {
            String transactionId = extras.getString("transactionId");
            String entryUuid = extras.getString("entryUuid");
            String marker = extras.getString("marker");
            byte[] candidateBytes = extras.getByteArray("candidateBytes");
            String expectedCandidateHash = extras.getString("expectedCandidateHash");
            if (transactionId == null
                || entryUuid == null
                || marker == null
                || candidateBytes == null
                || expectedCandidateHash == null) {
                return null;
            }
            String stageName = extras.getString("stage");
            String boundaryName = extras.getString("boundary");
            String modeName = extras.getString("mode");
            Fault fault = null;
            if (stageName != null && boundaryName != null && modeName != null) {
                try {
                    fault = new Fault(
                        Stage.valueOf(stageName),
                        FaultMode.valueOf(modeName),
                        Boundary.valueOf(boundaryName)
                    );
                } catch (IllegalArgumentException error) {
                    return null;
                }
            }
            return new CommitRequest(
                transactionId,
                entryUuid,
                marker,
                candidateBytes,
                expectedCandidateHash,
                fault
            );
        }
    }

    private static final class Ledger {
        final String transactionId;
        final String entryUuid;
        final String marker;
        final Revision baseRevision;
        final Revision candidateRevision;
        final LedgerState state;
        final String candidateFile;
        final String recoveryFile;
        final String sourceTempFile;

        Ledger(
            String transactionId,
            String entryUuid,
            String marker,
            Revision baseRevision,
            Revision candidateRevision,
            LedgerState state,
            String candidateFile,
            String recoveryFile,
            String sourceTempFile
        ) {
            this.transactionId = transactionId;
            this.entryUuid = entryUuid;
            this.marker = marker;
            this.baseRevision = baseRevision;
            this.candidateRevision = candidateRevision;
            this.state = state;
            this.candidateFile = candidateFile;
            this.recoveryFile = recoveryFile;
            this.sourceTempFile = sourceTempFile;
        }

        Ledger withCandidate(Revision revision, String file) {
            return new Ledger(
                transactionId,
                entryUuid,
                marker,
                baseRevision,
                revision,
                LedgerState.CANDIDATE_READY,
                file,
                recoveryFile,
                sourceTempFile
            );
        }

        Ledger withRecovery(String file) {
            return new Ledger(
                transactionId,
                entryUuid,
                marker,
                baseRevision,
                candidateRevision,
                LedgerState.INTENT,
                candidateFile,
                file,
                sourceTempFile
            );
        }

        Ledger withSourceTemp(String file) {
            return new Ledger(
                transactionId,
                entryUuid,
                marker,
                baseRevision,
                candidateRevision,
                state,
                candidateFile,
                recoveryFile,
                file
            );
        }

        Ledger withState(LedgerState newState) {
            return new Ledger(
                transactionId,
                entryUuid,
                marker,
                baseRevision,
                candidateRevision,
                newState,
                candidateFile,
                recoveryFile,
                sourceTempFile
            );
        }
    }

    private static final class LockSignal extends RuntimeException {
        final Stage stage;

        LockSignal(Stage stage) {
            this.stage = stage;
        }
    }

    private static final class CancelledSignal extends RuntimeException {
        final Stage stage;

        CancelledSignal(Stage stage) {
            this.stage = stage;
        }
    }

    private static final class ProcessDeathScheduled extends RuntimeException {
        final Stage stage;

        ProcessDeathScheduled(Stage stage) {
            this.stage = stage;
        }
    }
}
