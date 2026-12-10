package takagi.ru.monica.keepass.saf;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Test-APK-only provider. The provider is never merged into the release manifest. */
public final class SafAcceptanceDocumentsProvider extends DocumentsProvider {
    public static final String AUTHORITY = "takagi.ru.monica.test.saf-documents";
    public static final String DOCUMENT_ID = "task05-saf-root/acceptance.kdbx";
    public static final String CONTROL_URI = "content://" + AUTHORITY + "/control";
    public static final String DOCUMENT_URI = "content://" + AUTHORITY + "/document/" + DOCUMENT_ID;
    private static final String TAG = "Task05SafProvider";
    private static final String PREFS = "task05-saf-provider";
    private static final String MODE = "mode";
    private static final String ATTEMPTS = "writeAttempts";
    private static final int ROOT_FLAGS = DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD;
    private static final CountDownLatch RELEASE_BLOCKED_WRITE = new CountDownLatch(1);
    private static volatile CountDownLatch LAST_WRITE_COMPLETE = new CountDownLatch(0);

    @Override public boolean onCreate() {
        File parent = backingFile().getParentFile();
        return parent == null || parent.mkdirs() || parent.isDirectory();
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle result = new Bundle();
        if ("configure".equals(method)) {
            String mode = extras == null ? "normal" : extras.getString("mode", "normal");
            getContext().getSharedPreferences(PREFS, 0).edit()
                .putString(MODE, mode).putInt(ATTEMPTS, 0).commit();
            Log.i(TAG, "CONFIG mode=" + mode);
        } else if ("replace-source".equals(method)) {
            byte[] content = extras == null ? null : extras.getByteArray("bytes");
            if (content == null) throw new IllegalArgumentException("bytes required");
            File parent = backingFile().getParentFile();
            if (parent != null) parent.mkdirs();
            try (OutputStream output = new java.io.FileOutputStream(backingFile())) {
                output.write(content);
                output.flush();
            } catch (IOException error) {
                throw new IllegalStateException(error);
            }
            Log.i(TAG, "SOURCE_REPLACED bytes=" + content.length);
        } else if ("release-write".equals(method)) {
            RELEASE_BLOCKED_WRITE.countDown();
        } else if ("await-writes".equals(method)) {
            try {
                LAST_WRITE_COMPLETE.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(error);
            }
        }
        result.putString("mode", mode());
        result.putInt("writeAttempts", getContext().getSharedPreferences(PREFS, 0).getInt(ATTEMPTS, 0));
        return result;
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        final String[] columns = projection == null ? new String[] {
            DocumentsContract.Root.COLUMN_ROOT_ID,
            DocumentsContract.Root.COLUMN_DOCUMENT_ID,
            DocumentsContract.Root.COLUMN_TITLE,
            DocumentsContract.Root.COLUMN_FLAGS,
            DocumentsContract.Root.COLUMN_MIME_TYPES,
        } : projection;
        MatrixCursor cursor = new MatrixCursor(columns);
        MatrixCursor.RowBuilder row = cursor.newRow();
        for (String column : columns) {
            if (DocumentsContract.Root.COLUMN_ROOT_ID.equals(column)) row.add("task05-saf");
            else if (DocumentsContract.Root.COLUMN_DOCUMENT_ID.equals(column)) row.add("task05-saf-root");
            else if (DocumentsContract.Root.COLUMN_TITLE.equals(column)) row.add("Monica SAF Acceptance");
            else if (DocumentsContract.Root.COLUMN_FLAGS.equals(column)) row.add(ROOT_FLAGS);
            else if (DocumentsContract.Root.COLUMN_MIME_TYPES.equals(column)) row.add("application/*");
            else row.add(null);
        }
        return cursor;
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection) {
        return documentCursor(projection, documentId);
    }

    @Override
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder) {
        return documentCursor(projection, DOCUMENT_ID);
    }

    private Cursor documentCursor(String[] projection, String documentId) {
        final String[] columns = projection == null ? new String[] {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_FLAGS,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        } : projection;
        MatrixCursor cursor = new MatrixCursor(columns);
        MatrixCursor.RowBuilder row = cursor.newRow();
        for (String column : columns) {
            if (DocumentsContract.Document.COLUMN_DOCUMENT_ID.equals(column)) row.add(documentId);
            else if (DocumentsContract.Document.COLUMN_DISPLAY_NAME.equals(column)) {
                row.add("task05-saf-root".equals(documentId) ? "Monica SAF Acceptance" : "acceptance.kdbx");
            } else if (DocumentsContract.Document.COLUMN_MIME_TYPE.equals(column)) {
                row.add("task05-saf-root".equals(documentId)
                    ? DocumentsContract.Document.MIME_TYPE_DIR : "application/x-keepass");
            }
            else if (DocumentsContract.Document.COLUMN_FLAGS.equals(column)) {
                row.add("task05-saf-root".equals(documentId)
                    ? DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE
                    : DocumentsContract.Document.FLAG_SUPPORTS_WRITE | DocumentsContract.Document.FLAG_SUPPORTS_DELETE);
            } else if (DocumentsContract.Document.COLUMN_SIZE.equals(column)) {
                row.add("task05-saf-root".equals(documentId) ? null : backingFile().length());
            } else if (DocumentsContract.Document.COLUMN_LAST_MODIFIED.equals(column)) {
                row.add("task05-saf-root".equals(documentId) ? null : backingFile().lastModified());
            }
            else row.add(null);
        }
        return cursor;
    }

    @Override public String getDocumentType(String documentId) {
        return "task05-saf-root".equals(documentId)
            ? DocumentsContract.Document.MIME_TYPE_DIR : "application/x-keepass";
    }

    @Override
    public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
        throws FileNotFoundException {
        File file = backingFile();
        if (!mode.contains("w")) {
            if (!file.isFile()) throw new FileNotFoundException("Fixture source not seeded");
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        }

        int attempt = getContext().getSharedPreferences(PREFS, 0).getInt(ATTEMPTS, 0) + 1;
        getContext().getSharedPreferences(PREFS, 0).edit().putInt(ATTEMPTS, attempt).commit();
        String fault = mode();
        Log.i(TAG, "OPEN_WRITE mode=" + fault + " attempt=" + attempt + " pfdMode=" + mode);
        if (("fail-before-once".equals(fault) && attempt == 1)
            || ("restore-fail".equals(fault) && attempt > 1)) {
            throw new FileNotFoundException("Injected SAF write failure: " + fault + " attempt=" + attempt);
        }
        if ("block-write".equals(fault)) return blockedPipe();
        if ("partial-once".equals(fault) && attempt == 1) return transformPipe(file, false, true);
        if ("corrupt-once".equals(fault) && attempt == 1) return transformPipe(file, true, false);
        if ("restore-fail".equals(fault) && attempt == 1) return transformPipe(file, true, false);
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode));
    }

    private ParcelFileDescriptor transformPipe(File file, boolean corrupt, boolean truncate) throws FileNotFoundException {
        try {
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            CountDownLatch completed = new CountDownLatch(1);
            LAST_WRITE_COMPLETE = completed;
            Thread writer = new Thread(() -> {
                try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(pipe[0])) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = input.read(buffer)) >= 0) bytes.write(buffer, 0, count);
                    byte[] result = bytes.toByteArray();
                    if (corrupt && result.length > 0) result[0] ^= 1;
                    int length = truncate ? Math.max(1, result.length / 2) : result.length;
                    try (OutputStream output = new java.io.FileOutputStream(file)) {
                        output.write(result, 0, Math.min(length, result.length));
                    }
                    Log.i(TAG, "WRITE_TRANSFORM bytes=" + result.length + " persisted=" + length
                        + " corrupt=" + corrupt + " truncated=" + truncate);
                } catch (IOException error) {
                    Log.e(TAG, "WRITE_TRANSFORM_FAILED", error);
                } finally {
                    completed.countDown();
                }
            }, "task05-saf-provider-writer");
            writer.start();
            return pipe[1];
        } catch (IOException error) {
            FileNotFoundException wrapped = new FileNotFoundException("Cannot create injected SAF output pipe");
            wrapped.initCause(error);
            throw wrapped;
        }
    }

    private ParcelFileDescriptor blockedPipe() throws FileNotFoundException {
        try {
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            Thread writer = new Thread(() -> {
                try {
                    RELEASE_BLOCKED_WRITE.await(5, TimeUnit.MINUTES);
                    pipe[0].close();
                } catch (Exception error) {
                    Log.e(TAG, "BLOCKED_WRITE_RELEASE_FAILED", error);
                }
            }, "task05-saf-provider-blocked-writer");
            writer.start();
            return pipe[1];
        } catch (IOException error) {
            FileNotFoundException wrapped = new FileNotFoundException("Cannot create blocked SAF output pipe");
            wrapped.initCause(error);
            throw wrapped;
        }
    }

    private String mode() {
        return getContext().getSharedPreferences(PREFS, 0).getString(MODE, "normal");
    }

    private File backingFile() {
        return new File(getContext().getFilesDir(), "task05-saf-acceptance.kdbx");
    }

    @Override public String createDocument(String parentDocumentId, String mimeType, String displayName)
        throws FileNotFoundException { throw new FileNotFoundException("Fixture exposes a seeded source only"); }
    @Override public void deleteDocument(String documentId) throws FileNotFoundException {
        if (!backingFile().delete()) throw new FileNotFoundException("Fixture cleanup failed");
    }
    @Override public String renameDocument(String documentId, String displayName) throws FileNotFoundException {
        throw new FileNotFoundException("Fixture document name is fixed");
    }
    @Override public String moveDocument(String documentId, String sourceParentDocumentId, String targetParentDocumentId)
        throws FileNotFoundException { throw new FileNotFoundException("Fixture does not support moves"); }
    @Override public String copyDocument(String documentId, String targetParentDocumentId)
        throws FileNotFoundException { throw new FileNotFoundException("Fixture does not support copies"); }
    @Override public boolean isChildDocument(String parentDocumentId, String documentId) {
        return "task05-saf-root".equals(parentDocumentId) && DOCUMENT_ID.equals(documentId);
    }
}
