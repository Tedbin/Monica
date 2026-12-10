package takagi.ru.monica.keepass;

import android.os.Bundle;
import takagi.ru.monica.keepass.IActiveVaultUnlockCallback;

/**
 * Same-UID, non-exported broker for a user-presence unlock in the main process.
 *
 * The caller cannot supply a UID, PID, process name or request id: the broker
 * derives the caller from Binder and mints the request id itself.
 */
interface IActiveVaultUnlockBroker {
    Bundle requestUnlock(in Bundle request, in IActiveVaultUnlockCallback callback) = 1;

    void cancel(in Bundle request) = 2;
}
