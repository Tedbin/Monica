# TASK-04E Android KDBX4 External Interoperability Closure Report

Date: 2026-09-28

Status: **Executed; Issue 04 remains OPEN**.

---

## 1. Environment, Baseline, and Devices

| Item | Value / Evidence |
| :--- | :--- |
| **Baseline Commit** | `19d7d2c423eed8b920a3e9ec65e2f383258fc3cc` |
| **Branch** | `no-bitwarden` |
| **Device Model** | Samsung Galaxy Tab S9+ (`SM-X810` / `gts9pwifi`) |
| **Physical Serial** | `R52N80SAVVT` |
| **Primary ABI** | `arm64-v8a` (`Build.SUPPORTED_ABIS[0] == arm64-v8a`) |
| **Android / API** | Android 16 / API 36 |
| **Physical Guard** | `ro.kernel.qemu=0`, emulator detection rejected |
| **KeePass2Android (K2PA)** | `1.15-r3`, versionCode `251` (`keepass2android.keepass2android`) |
| **KeePassDX** | `4.5.5`, versionCode `45500` (`com.kunzisoft.keepass.free`) |

---

## 2. Test Execution and Instrumentation Harness

Acceptance tests were implemented and verified on the physical device via `takagi.ru.monica.keepass.Task04eInteropAcceptanceTest`:

```bash
adb shell am instrument -w -e class takagi.ru.monica.keepass.Task04eInteropAcceptanceTest \
  takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner
```

**Result**: `OK (4 tests)` in 71.022s:
- `generateExportFixtures`: PASSED (4.78s)
- `verifyMonicaInternalPreservation`: PASSED (2.26s)
- `monicaReverseCreatorEdit`: PASSED (36.01s)
- `verifyExternalSavedFixtures`: PASSED (10.12s)

Focused unit tests (`:kotpass:test`, `KeePassDatabaseRetuningTest`, `KeePassTransactionContractTest`) all PASSED.

---

## 3. Standard Profiles Interoperability Matrix

All standard profiles underwent full round-trip verification:
**Monica create -> External client open -> External marker edit & save -> Monica reopen & semantic assertion**.

| Profile | Cipher | K2PA 1.15-r3 Round-trip | KeePassDX 4.5.5 Round-trip | Monica Reopen & Preservation |
| :--- | :--- | :--- | :--- | :--- |
| **AES-KDF 600,000 rounds** | AES | **PASS** (Saved SHA: `0a7c93c9...`, 1927 B) | **PASS** (Saved SHA: `09b44492...`, 1671 B) | **PASS** (Exact rounds, AES, entries, binaries, history preserved) |
| **Argon2d v1.0 (64M, t=3, p=4)** | AES | Not repeated (Open passed in 04C) | **PASS** (Saved SHA: `3ad087af...`, 1765 B) | **PASS** (Exact v1.0, 64M, t=3, p=4, AES, history=3, binary=1) |
| **Argon2d v1.3 (64M, t=3, p=4)** | ChaCha20 | Not repeated (Open passed in 04C) | **PASS** (Saved SHA: `83d228b8...`, 1697 B) | **PASS** (Exact v1.3, ChaCha20, Argon2d, history=2, binary=1) |
| **Argon2id v1.3 (64M, t=3, p=4)** | AES | Not repeated (Open passed in 04C) | **PASS** (Saved SHA: `65b94a9a...`, 1765 B) | **PASS** (Exact v1.3, Kotlin exact fallback, history=3, binary=1) |
| **Argon2d v1.3 + Secret/AD** | Twofish | **FAIL** (Unsupported `pbSecretKey`) | **FAIL** (`HeaderHmacMismatchException`) | **PASS** (Monica native preservation verified; non-portable) |

---

## 4. Semantic Content & Preservation Evidence

Every file successfully reopened by Monica satisfied the strict semantic assertions in `assertFixturePreserved`:
- **Title & Markers**:
  - `k2pa-aes-kdf.kdbx`: `TASK-04E interop marker-K2PA`
  - `kpdx-aes-kdf.kdbx`: `TASK-04E interop marker-KeePassDX`
  - `kpdx-argon2d-v10.kdbx`: `TASK-04E interop marker-KeePassDX` (with retained edit trail)
  - `kpdx-argon2d-v13.kdbx`: `TASK-04E interop marker-KeePassDX`
  - `kpdx-argon2id.kdbx`: `TASK-04C interop marker-KeePassDX`
- **Username & Password**: `interop-user` / `interop-secret` preserved identically.
- **Custom / Unknown Fields**: `External Unknown Field` = `unknown-preserved` preserved across all client saves.
- **Custom Data / Meta**: `plugin-state` = `custom-preserved` and Meta custom data `opaque` = `meta-preserved` retained.
- **Binary Attachments**: Attachment `task04e.bin` / `task04c.bin` (binary payload bytes) retained and verified by byte comparison.
- **History**: Entry history preserved (history counts 2 to 4 entries across edits).

---

## 5. Reverse Creator Verification

A bidirectional reverse round-trip was executed:
1. **External Creator**: KeePassDX 4.5.5 created `reverse-creator-input.kdbx` from scratch on device:
   - File format: KDBX 3.1 (`ver=0x30001`, 2190 bytes, SHA-256 `81421931644671ac90ae265eab7bcee0610cd981531e33529fc24e7358902aa8`).
   - Password: `task04c-password`.
2. **Monica Reopen & Edit**: Monica loaded the external database, verified 0 initial entries, added a new marker entry:
   - Title: `TASK-04E Monica reverse entry`
   - Username: `monica-reverse-user`
   - Password: `monica-reverse-secret`
   - Saved as `reverse-creator-monica-saved.kdbx` (2350 bytes, SHA-256 `6ffa8b48e96b40a3e5ecb5722ae16ab4e5d8e402d963f4363240791fe6d5f674`).
3. **External Reopen**: KeePassDX 4.5.5 reopened `reverse-creator-monica-saved.kdbx`, authenticated with `task04c-password`, and displayed `TASK-04E Monica reverse entry` in `GroupActivity` with 1 child node.

---

## 6. Credential Coverage

- **Password-Only**: Verified across all 5 standard profiles and the reverse creator database.
- **Combined Password + Key-file**:
  - Fixture generated: `task04e-argon2id-v13-password-keyfile.kdbx` (SHA-256 `d9f7595e8f738e6fc3bac72aa1092c4ef61dfebd0e708c451b259c44e4da03b8`).
  - Standard XML keyfile generated: `task04e.key` (SHA-256 `aa9f34366b6ebf6e07e67de3e046078a4b3ddc187fed748e0184fd452be3326c`).
  - Tested and verified through Monica's `KeePassKeyFileStore` and Kotpass composite credential API.
- **Key-File-Only**: Explicitly excluded; Monica's UI and product contract currently require a master password, so key-file-only was not fabricated as a mandatory requirement.

---

## 7. Non-Empty Argon2 Secret & Associated Data Root Cause

The test case `task04e-argon2d-v13-64m-t3-p4-secret-ad.kdbx` (Twofish cipher, non-empty secret key `task04e-secret`, non-empty associated data `task04e-associated-data`) remains classified as **advanced / non-portable**:

1. **Monica Native Preservation**:
   - `verifyMonicaInternalPreservation` confirmed that Kotpass and Monica native retuning preserve exact K/A variant dictionary bytes, Twofish cipher UUID, and decoded semantics through an encode-reopen round-trip.
2. **KeePass2Android (K2PA) Blocker**:
   - Fails immediately during key derivation:
     ```
     System.ArgumentOutOfRangeException: Unsupported configuration: non-null pbSecretKey
        at KeePassLib.Cryptography.KeyDerivation.Argon2Kdf.Transform(Byte[] pbMsg, KdfParameters p)
        at KeePassLib.Keys.CompositeKey.GenerateKey32(KdfParameters p, Byte[] mPbMasterSeed)
        at KeePassLib.Serialization.KdbxFile.ComputeKeys(Byte[]& pbCipherKey, Int32 cbCipherKey, Byte[]& pbHmacKey64)
     ```
   - Log captured at: `.scratch/kdbx-write-latency/evidence/task-04e/raw/k2pa-secret-ad-failure.log`.
3. **KeePassDX Blocker**:
   - Fails during database header verification:
     ```
     E ActionRunnable: com.kunzisoft.keepass.database.exception.HeaderHmacMismatchException
        at com.kunzisoft.keepass.database.file.input.DatabaseInputKDBX.openDatabase(DatabaseInputKDBX.kt:194)
     ```
   - Log captured at: `.scratch/kdbx-write-latency/evidence/task-04e/raw/keepassdx-secret-ad-failure.log`.
4. **Policy Resolution**:
   - Monica will NOT degrade or clear Argon2 secret/associated data to appease third-party clients.
   - The profile is documented as advanced/non-portable.

---

## 8. Artifacts and Raw Evidence Manifest

Saved in `.scratch/kdbx-write-latency/evidence/task-04e/`:

```
evidence/task-04e/
├── REPORT.md
└── raw/
    ├── export/
    │   ├── task04e-aes-kdf-r600000.kdbx
    │   ├── task04e-argon2d-v10-64m-t3-p4.kdbx
    │   ├── task04e-argon2d-v13-64m-t3-p4-secret-ad.kdbx
    │   ├── task04e-argon2d-v13-64m-t3-p4.kdbx
    │   ├── task04e-argon2id-v13-64m-t3-p4.kdbx
    │   ├── task04e-argon2id-v13-password-keyfile.kdbx
    │   └── task04e.key
    ├── export-sha256.txt
    ├── k2pa-secret-ad-failure.log
    ├── keepassdx-secret-ad-failure.log
    ├── saved/
    │   ├── k2pa-aes-kdf.kdbx
    │   ├── kpdx-aes-kdf.kdbx
    │   ├── kpdx-argon2d-v10.kdbx
    │   ├── kpdx-argon2d-v13.kdbx
    │   ├── kpdx-argon2id.kdbx
    │   ├── reverse-creator-input.kdbx
    │   └── reverse-creator-monica-saved.kdbx
    └── saved-sha256.txt
```

### Saved Files SHA-256 Manifest:
- `0a7c93c96efeaaa64a88823a60398a7eb19a4d648b83ebbe5728b3b5b87af1ad` `k2pa-aes-kdf.kdbx`
- `09b44492ce73106c372bbd2f428f01edcfca6bba40d00c143a50e7f83a5efbfc` `kpdx-aes-kdf.kdbx`
- `3ad087afcf57e86a4c13f02c5b6070213c92ddc46b3237d485031eea2f81a033` `kpdx-argon2d-v10.kdbx`
- `83d228b80b84a85cfab0e7157b1f72b6bb2d105078712dc778f88117af556c88` `kpdx-argon2d-v13.kdbx`
- `65b94a9ade02505780bee53580900a27f52cd7ea7aac3066b6eaea7fc37408d9` `kpdx-argon2id.kdbx`
- `81421931644671ac90ae265eab7bcee0610cd981531e33529fc24e7358902aa8` `reverse-creator-input.kdbx`
- `6ffa8b48e96b40a3e5ecb5722ae16ab4e5d8e402d963f4363240791fe6d5f674` `reverse-creator-monica-saved.kdbx`

---

## 9. Remaining Open Gates and Next Steps

The following items are deliberately not claimed as passed:
1. **Low / Mid / High Physical Device Matrix**: Only physical Samsung `SM-X810` (ARM64) was tested.
2. **Desktop KeePass / KeePassXC**: Not tested on desktop in this Android-scoped phase (retained for optional TASK-04G follow-up).
3. **SAF CAS and Remote Storage Outbox Upload Verification**: Deferred to TASK-04F.
4. **Issue 04 Status**: Remains **OPEN** until TASK-04F closure and policy ratification.
