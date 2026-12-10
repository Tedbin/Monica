package takagi.ru.monica.keepass.kdx04;

import android.os.Binder;
import android.os.Bundle;
import android.os.Parcel;
import android.os.RemoteException;

/**
 * KDX-04-B test-only Binder endpoint hosted in the instrumentation process.
 *
 * Keeping the transaction plumbing in Java avoids loading this test APK's
 * Kotlin runtime in the independent provider process; only the provider's
 * transaction codes cross the boundary. The handler runs in the app process.
 */
public final class Kdx04bMainBinder extends Binder {
    public interface Handler {
        Bundle handle(int code, Bundle arguments, int callingUid, int callingPid);
    }

    private final Handler handler;

    public Kdx04bMainBinder(Handler handler) {
        this.handler = handler;
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
        throws RemoteException {
        if (!isKdx04bCode(code)) {
            return super.onTransact(code, data, reply, flags);
        }
        Bundle arguments = data.readBundle(getClass().getClassLoader());
        Bundle result = handler.handle(
            code,
            arguments == null ? new Bundle() : arguments,
            Binder.getCallingUid(),
            Binder.getCallingPid()
        );
        reply.writeBundle(result);
        return true;
    }

    private static boolean isKdx04bCode(int code) {
        return code == Kdx04bIpcProtocol.CODE_REQUEST_LEASE
            || code == Kdx04bIpcProtocol.CODE_READ
            || code == Kdx04bIpcProtocol.CODE_READ_LATE
            || code == Kdx04bIpcProtocol.CODE_COMPLETE
            || code == Kdx04bIpcProtocol.CODE_CANCEL;
    }
}
