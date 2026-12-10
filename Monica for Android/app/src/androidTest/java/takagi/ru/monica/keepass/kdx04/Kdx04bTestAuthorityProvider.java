package takagi.ru.monica.keepass.kdx04;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;

import java.util.UUID;

/**
 * KDX-04-B test-only independent-process provider.
 *
 * It holds no vault content and never opens a KDBX or Room. It only forwards
 * requests to the main-process agent over a Binder the instrumentation process
 * binds into this process, so the production authority stays in the app
 * process and every request still crosses a real process boundary.
 *
 * The test APK has a different UID from the target app, so exported=false would
 * make the provider unreachable from AndroidJUnitRunner. It is exported only to
 * same-signature callers and rejects every other package in code. It is
 * declared only in the androidTest manifest and is never production IPC.
 */
public final class Kdx04bTestAuthorityProvider extends ContentProvider {
    public static final String AUTHORITY_SUFFIX = ".kdx04b.authority";

    private static final String TARGET_PACKAGE = "takagi.ru.monica";

    private final String processNonce = UUID.randomUUID().toString();
    private final IBinder deathBinder = new Binder();
    private volatile IBinder agent;

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        requireCaller();
        Bundle safeExtras = extras == null ? new Bundle() : new Bundle(extras);
        switch (method) {
            case Kdx04bIpcProtocol.METHOD_BIND_AGENT:
                agent = safeExtras.getBinder(Kdx04bIpcProtocol.KEY_AGENT);
                return status();
            case Kdx04bIpcProtocol.METHOD_STATUS:
                return status();
            case Kdx04bIpcProtocol.METHOD_REQUEST_LEASE:
                return forward(Kdx04bIpcProtocol.CODE_REQUEST_LEASE, safeExtras);
            case Kdx04bIpcProtocol.METHOD_READ:
                return forward(Kdx04bIpcProtocol.CODE_READ, safeExtras);
            case Kdx04bIpcProtocol.METHOD_READ_LATE:
                return forward(Kdx04bIpcProtocol.CODE_READ_LATE, safeExtras);
            case Kdx04bIpcProtocol.METHOD_COMPLETE:
                return forward(Kdx04bIpcProtocol.CODE_COMPLETE, safeExtras);
            case Kdx04bIpcProtocol.METHOD_CANCEL:
                return forward(Kdx04bIpcProtocol.CODE_CANCEL, safeExtras);
            case Kdx04bIpcProtocol.METHOD_DIE:
                return die();
            default:
                return failure("UnsupportedMethod");
        }
    }

    private void requireCaller() {
        int uid = Binder.getCallingUid();
        PackageManager packageManager = getContext().getPackageManager();
        if (packageManager.checkSignatures(uid, Process.myUid())
            != PackageManager.SIGNATURE_MATCH) {
            throw new SecurityException("KDX-04-B test provider requires a same-signature caller");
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
            throw new SecurityException("Unexpected KDX-04-B test caller package");
        }
    }

    private Bundle forward(int code, Bundle extras) {
        IBinder target = agent;
        if (target == null) {
            return failure("AgentUnbound");
        }
        Bundle arguments = new Bundle(extras);
        arguments.putInt(Kdx04bIpcProtocol.KEY_PROVIDER_PID, Process.myPid());
        arguments.putBinder(Kdx04bIpcProtocol.KEY_DEATH_BINDER, deathBinder);

        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeBundle(arguments);
            if (!target.transact(code, data, reply, 0)) {
                return failure("AgentRejected");
            }
            reply.setDataPosition(0);
            Bundle result = reply.readBundle(Kdx04bIpcProtocol.class.getClassLoader());
            return result == null ? failure("AgentRejected") : result;
        } catch (RemoteException | RuntimeException exception) {
            return failure("AgentUnavailable");
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private Bundle status() {
        Bundle result = success();
        result.putInt("providerUid", Process.myUid());
        result.putInt("providerPid", Process.myPid());
        result.putString("processName", processName());
        result.putString("processNonce", processNonce);
        result.putBoolean("agentBound", agent != null);
        return result;
    }

    private Bundle die() {
        Thread killer = new Thread(() -> {
            try {
                Thread.sleep(150L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            Process.killProcess(Process.myPid());
        }, "kdx04b-provider-kill");
        killer.start();
        Bundle result = success();
        result.putBoolean("scheduled", true);
        return result;
    }

    private static Bundle success() {
        Bundle result = new Bundle();
        result.putString(Kdx04bIpcProtocol.KEY_STATUS, Kdx04bIpcProtocol.STATUS_OK);
        return result;
    }

    private static Bundle failure(String failure) {
        Bundle result = new Bundle();
        result.putString(Kdx04bIpcProtocol.KEY_STATUS, Kdx04bIpcProtocol.STATUS_FAILURE);
        result.putString(Kdx04bIpcProtocol.KEY_FAILURE, failure);
        return result;
    }

    private String processName() {
        // ApplicationInfo.processName is the package's main process, not this one.
        String name = android.app.Application.getProcessName();
        return name == null ? "" : name;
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
}
