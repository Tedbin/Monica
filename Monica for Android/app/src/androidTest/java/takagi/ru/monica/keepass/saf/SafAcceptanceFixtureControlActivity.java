package takagi.ru.monica.keepass.saf;

import android.app.Activity;
import android.content.ContentResolver;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

/**
 * Test-APK-only control process. It runs with the provider UID and is used only to seed synthetic
 * bytes and configure deterministic faults. The target app still needs a DocumentsUI grant.
 */
public final class SafAcceptanceFixtureControlActivity extends Activity {
    private static final String TAG = "Task05SafFixture";
    private static final Uri CONTROL_URI = Uri.parse(SafAcceptanceDocumentsProvider.CONTROL_URI);
    private static final Uri DOCUMENT_URI = Uri.parse(SafAcceptanceDocumentsProvider.DOCUMENT_URI);

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        final String mode = getIntent().getStringExtra("safMode");
        final String sourcePath = getIntent().getStringExtra("sourcePath");
        new Thread(() -> {
            try {
                control(mode == null ? "seed" : mode, sourcePath);
                Log.i(TAG, "CONTROL_SUCCESS mode=" + mode);
            } catch (Throwable error) {
                Log.e(TAG, "CONTROL_FAILED mode=" + mode, error);
            } finally {
                runOnUiThread(this::finishAndRemoveTask);
            }
        }, "task05-saf-fixture-control").start();
    }

    private void control(String mode, String sourcePath) throws IOException {
        ContentResolver resolver = getContentResolver();
        if ("seed".equals(mode)) {
            if (sourcePath == null || sourcePath.isEmpty()) {
                throw new IOException("sourcePath is required for seed");
            }
            byte[] bytes = readFile(new File(sourcePath));
            call(resolver, "configure", extras("mode", "normal"));
            Bundle seed = new Bundle();
            seed.putByteArray("bytes", bytes);
            call(resolver, "replace-source", seed);
            Log.i(TAG, "SEEDED document=" + DOCUMENT_URI + " bytes=" + bytes.length
                    + " sha256=" + sha256Hex(bytes));
            return;
        }
        if ("read".equals(mode)) {
            byte[] bytes;
            try (java.io.InputStream input = resolver.openInputStream(DOCUMENT_URI)) {
                if (input == null) throw new IOException("provider returned no input stream");
                bytes = input.readAllBytes();
            }
            Log.i(TAG, "READ document=" + DOCUMENT_URI + " bytes=" + bytes.length
                    + " sha256=" + sha256Hex(bytes));
            return;
        }
        if ("normal".equals(mode) || "fail-before-once".equals(mode)
                || "partial-once".equals(mode) || "corrupt-once".equals(mode)
                || "restore-fail".equals(mode) || "block-write".equals(mode)) {
            call(resolver, "configure", extras("mode", mode));
            Log.i(TAG, "CONFIGURED mode=" + mode + " document=" + DOCUMENT_URI);
            return;
        }
        if ("release-write".equals(mode) || "await-writes".equals(mode)) {
            call(resolver, mode, null);
            return;
        }
        throw new IOException("Unsupported safMode=" + mode);
    }

    private Bundle call(ContentResolver resolver, String method, Bundle extras) {
        Bundle result = resolver.call(CONTROL_URI, method, null, extras);
        if (result == null) throw new IllegalStateException("No provider result for " + method);
        return result;
    }

    private static Bundle extras(String key, String value) {
        Bundle extras = new Bundle();
        extras.putString(key, value);
        return extras;
    }

    private static byte[] readFile(File file) throws IOException {
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
            return output.toByteArray();
        }
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte value : digest) result.append(String.format("%02x", value & 0xff));
            return result.toString();
        } catch (java.security.GeneralSecurityException error) {
            throw new IllegalStateException(error);
        }
    }
}
