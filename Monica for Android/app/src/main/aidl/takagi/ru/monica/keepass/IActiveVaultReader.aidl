package takagi.ru.monica.keepass;

import android.os.Bundle;
import android.os.IBinder;

/**
 * Same-UID, non-exported read facade for the main-process vault authority.
 *
 * There is deliberately no remote open, lock or grant-issuance method.
 */
interface IActiveVaultReader {
    Bundle requestLease(in Bundle request, IBinder deathToken) = 1;

    Bundle list(in Bundle request) = 2;

    Bundle search(in Bundle request) = 3;

    Bundle detail(in Bundle request) = 4;

    Bundle complete(in Bundle request) = 5;

    Bundle cancel(in Bundle request) = 6;

    Bundle listPanel(in Bundle request) = 7;

    Bundle panelOtpCode(in Bundle request) = 8;

    Bundle panelFillFields(in Bundle request) = 9;

    Bundle leaseStatus(in Bundle request) = 10;

    void destroy() = 16777114;
}
