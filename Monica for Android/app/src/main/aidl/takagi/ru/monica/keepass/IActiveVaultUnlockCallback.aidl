package takagi.ru.monica.keepass;

import android.os.Bundle;

/**
 * One-way result channel for a pending unlock request.
 *
 * The main process never sends passwords, keys or KDBX content here: a success
 * bundle contains only the one-time grant handle and its lifetime.
 */
oneway interface IActiveVaultUnlockCallback {
    void onResult(in Bundle result) = 1;
}
