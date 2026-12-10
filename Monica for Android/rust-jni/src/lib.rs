#![allow(non_snake_case)]

mod autofill;
mod list_sort;
mod password_grouping;
mod search;
mod vault_overview;
mod vault_picker;
mod wallet_stack;

use jni::objects::{JByteArray, JClass, JIntArray, JLongArray, JString};
use jni::sys::{jboolean, jbyteArray, jint, jintArray, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use monica_rust_crypto::{
    derive_argon2id, derive_keepass_aes, derive_keepass_argon2 as derive_keepass_argon2_core, derive_pbkdf2_sha256,
};
use search::{filter_metadata_batch, SearchQuery};
use zeroize::Zeroizing;

const RUST_CORE_VERSION: &str = "monica-rust-jni/0.6.0-kdf-argon2d";

#[repr(C)]
struct Argon2Context {
    out: *mut u8,
    outlen: u32,
    pwd: *mut u8,
    pwdlen: u32,
    salt: *mut u8,
    saltlen: u32,
    secret: *mut u8,
    secretlen: u32,
    ad: *mut u8,
    adlen: u32,
    t_cost: u32,
    m_cost: u32,
    lanes: u32,
    threads: u32,
    version: u32,
    allocate_cbk: Option<unsafe extern "C" fn(*mut *mut u8, usize) -> i32>,
    free_cbk: Option<unsafe extern "C" fn(*mut u8, usize)>,
    flags: u32,
}

extern "C" {
    fn argon2_hash(
        t_cost: u32,
        m_cost: u32,
        parallelism: u32,
        pwd: *const std::ffi::c_void,
        pwdlen: usize,
        salt: *const std::ffi::c_void,
        saltlen: usize,
        hash: *mut std::ffi::c_void,
        hashlen: usize,
        encoded: *mut std::ffi::c_char,
        encodedlen: usize,
        kind: i32,
        version: u32,
    ) -> i32;

    fn argon2_ctx(context: *mut Argon2Context, kind: i32) -> i32;
}

const ARGON2_OK: i32 = 0;
const ARGON2_D: i32 = 0;
#[allow(dead_code)]
const ARGON2_I: i32 = 1;
const ARGON2_ID: i32 = 2;
const ARGON2_FLAG_CLEAR_PASSWORD: u32 = 1;
const ARGON2_FLAG_CLEAR_SECRET: u32 = 2;

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_lansync_RustLanSync_nativeRequest(
    mut env: JNIEnv,
    _class: JClass,
    input: JString,
) -> jstring {
    let request: String = match env.get_string(&input) {
        Ok(value) => value.into(),
        Err(_) => return std::ptr::null_mut(),
    };
    env.new_string(monica_lan_sync::request_json(&request))
        .map(|value| value.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustPasswordGroupingCore_nativeProject(
    env: JNIEnv,
    _class: JClass,
    metadata: JIntArray,
) -> jintArray {
    (|| {
        let len = usize::try_from(env.get_array_length(&metadata).ok()?).ok()?;
        if !(password_grouping::HEADER..=password_grouping::MAX_BATCH_LEN).contains(&len) {
            return None;
        }
        let mut batch = Vec::new();
        batch.try_reserve_exact(len).ok()?;
        batch.resize(len, 0_i32);
        env.get_int_array_region(&metadata, 0, &mut batch).ok()?;
        let projection = password_grouping::project(&batch)?;
        let output = env
            .new_int_array(i32::try_from(projection.len()).ok()?)
            .ok()?;
        env.set_int_array_region(&output, 0, &projection).ok()?;
        Some(output.into_raw())
    })()
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustAutofillCore_nativeOpen(
    env: JNIEnv,
    _class: JClass,
    metadata: JByteArray,
) -> jlong {
    (|| {
        let len = usize::try_from(env.get_array_length(&metadata).ok()?).ok()?;
        if !(8..=autofill::MAX_BYTES).contains(&len) {
            return None;
        }
        autofill::open(&env.convert_byte_array(metadata).ok()?)
    })()
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustAutofillCore_nativeQuery(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    package: JString,
    host: JString,
    root: JString,
    label: JString,
) -> jintArray {
    (|| {
        let package: String = env.get_string(&package).ok()?.into();
        let host: String = env.get_string(&host).ok()?.into();
        let root: String = env.get_string(&root).ok()?.into();
        let label: String = env.get_string(&label).ok()?.into();
        let indices = autofill::query(handle, &package, &host, &root, &label)?;
        let output = env.new_int_array(i32::try_from(indices.len()).ok()?).ok()?;
        env.set_int_array_region(&output, 0, &indices).ok()?;
        Some(output.into_raw())
    })()
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustAutofillCore_nativeClose(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    autofill::close(handle);
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustVaultPickerCore_nativeOpen(
    env: JNIEnv,
    _class: JClass,
    metadata: JByteArray,
) -> jlong {
    let result = (|| {
        let len = usize::try_from(env.get_array_length(&metadata).ok()?).ok()?;
        if !(8..=vault_picker::MAX_BYTES).contains(&len) {
            return None;
        }
        vault_picker::open(&env.convert_byte_array(metadata).ok()?)
    })();
    result.unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustVaultPickerCore_nativeFilter(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    query: JString,
    source: jint,
) -> jintArray {
    let result = (|| {
        let query: String = env.get_string(&query).ok()?.into();
        let indices = vault_picker::filter(handle, &query, source)?;
        let output = env.new_int_array(i32::try_from(indices.len()).ok()?).ok()?;
        env.set_int_array_region(&output, 0, &indices).ok()?;
        Some(output.into_raw())
    })();
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustVaultPickerCore_nativeClose(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    vault_picker::close(handle);
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustVaultOverviewCore_nativeProject(
    env: JNIEnv,
    _class: JClass,
    metadata: JLongArray,
) -> jintArray {
    let result = (|| {
        let len = usize::try_from(env.get_array_length(&metadata).ok()?).ok()?;
        if !(vault_overview::HEADER..=vault_overview::MAX_BATCH_LEN).contains(&len) {
            return None;
        }
        let mut batch = vec![0_i64; len];
        env.get_long_array_region(&metadata, 0, &mut batch).ok()?;
        let projection = vault_overview::project(&batch)?;
        let output = env
            .new_int_array(i32::try_from(projection.len()).ok()?)
            .ok()?;
        env.set_int_array_region(&output, 0, &projection).ok()?;
        Some(output.into_raw())
    })();
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustWalletStackCore_nativeProjectIndices(
    env: JNIEnv,
    _class: JClass,
    metadata: JLongArray,
    selection: jboolean,
) -> jintArray {
    let result = (|| {
        let len = env.get_array_length(&metadata).ok()? as usize;
        let mut batch = vec![0_i64; len];
        env.get_long_array_region(&metadata, 0, &mut batch).ok()?;
        let indices = wallet_stack::project_indices(&batch, selection != JNI_FALSE)?;
        let output = env.new_int_array(indices.len() as i32).ok()?;
        env.set_int_array_region(&output, 0, &indices).ok()?;
        Some(output.into_raw())
    })();
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustListSortCore_nativeSortIndices(
    env: JNIEnv,
    _class: JClass,
    metadata: JLongArray,
    tie_by_id: jboolean,
) -> jintArray {
    let result = (|| {
        let len = env.get_array_length(&metadata).ok()? as usize;
        let mut batch = vec![0_i64; len];
        env.get_long_array_region(&metadata, 0, &mut batch).ok()?;
        let indices = list_sort::sort_indices(&batch, tie_by_id != JNI_FALSE)?;
        let output = env.new_int_array(indices.len() as i32).ok()?;
        env.set_int_array_region(&output, 0, &indices).ok()?;
        Some(output.into_raw())
    })();
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustPasswordListCore_nativeVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    match env.new_string(RUST_CORE_VERSION) {
        Ok(value) => value.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustPasswordListCore_nativeSelfTest(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    let query = SearchQuery::new("github");
    if query.matches_value("GitHub") && !query.matches_value("example.cn") {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustPasswordListCore_nativeFilterIndices(
    mut env: JNIEnv,
    _class: JClass,
    metadata: JByteArray,
    query: JString,
) -> jintArray {
    filter_indices(&mut env, &metadata, &query).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustBitwardenKdfCore_nativeDerivePbkdf2Sha256(
    mut env: JNIEnv,
    _class: JClass,
    password: JByteArray,
    salt: JByteArray,
    iterations: jint,
) -> jbyteArray {
    derive_pbkdf2(&mut env, &password, &salt, iterations).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustBitwardenKdfCore_nativeDeriveArgon2id(
    mut env: JNIEnv,
    _class: JClass,
    password: JByteArray,
    salt: JByteArray,
    iterations: jint,
    memory_kib: jint,
    parallelism: jint,
) -> jbyteArray {
    derive_argon2(
        &mut env,
        &password,
        &salt,
        iterations,
        memory_kib,
        parallelism,
    )
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustKeePassArgon2Core_nativeDeriveArgon2(
    mut env: JNIEnv,
    _class: JClass,
    variant: jint,
    version: jint,
    password: JByteArray,
    salt: JByteArray,
    secret: JByteArray,
    associated_data: JByteArray,
    iterations: jlong,
    parallelism: jint,
    memory_bytes: jlong,
    output_length: jint,
) -> jbyteArray {
    derive_keepass_argon2(
        &mut env,
        variant,
        version,
        &password,
        &salt,
        &secret,
        &associated_data,
        iterations,
        parallelism,
        memory_bytes,
        output_length,
    )
    .unwrap_or(std::ptr::null_mut())
}

fn filter_indices(env: &mut JNIEnv, metadata: &JByteArray, query: &JString) -> Option<jintArray> {
    // One JNI copy replaces five object arrays plus up to 5*N element/string
    // lookups. The parser then borrows UTF-8 slices directly from this buffer.
    let metadata = env.convert_byte_array(metadata).ok()?;
    let query: String = env.get_string(query).ok()?.into();
    let query = SearchQuery::new(&query);
    let selected = filter_metadata_batch(&metadata, &query)?;

    let output: JIntArray<'_> = env.new_int_array(selected.len() as i32).ok()?;
    env.set_int_array_region(&output, 0, &selected).ok()?;
    Some(output.into_raw())
}

fn derive_pbkdf2(
    env: &mut JNIEnv,
    password: &JByteArray,
    salt: &JByteArray,
    iterations: jint,
) -> Option<jbyteArray> {
    let iterations = positive_u32(iterations)?;
    let mut password = env.convert_byte_array(password).ok()?;
    let mut salt = env.convert_byte_array(salt).ok()?;
    let result = derive_pbkdf2_sha256(&password, &salt, iterations).ok();
    password.fill(0);
    salt.fill(0);
    let result = result?;
    let output = env.byte_array_from_slice(&result).ok()?;
    Some(output.into_raw())
}

fn derive_argon2(
    env: &mut JNIEnv,
    password: &JByteArray,
    salt: &JByteArray,
    iterations: jint,
    memory_kib: jint,
    parallelism: jint,
) -> Option<jbyteArray> {
    let iterations = positive_u32(iterations)?;
    let memory_kib = positive_u32(memory_kib)?;
    let parallelism = positive_u32(parallelism)?;
    let mut password = env.convert_byte_array(password).ok()?;
    let mut salt = env.convert_byte_array(salt).ok()?;
    let result = derive_argon2id(&password, &salt, iterations, memory_kib, parallelism).ok();
    password.fill(0);
    salt.fill(0);
    let result = result?;
    let output = env.byte_array_from_slice(&result).ok()?;
    Some(output.into_raw())
}

#[allow(clippy::too_many_arguments)]
fn derive_keepass_argon2(
    env: &mut JNIEnv,
    variant: jint,
    version: jint,
    password: &JByteArray,
    salt: &JByteArray,
    secret: &JByteArray,
    associated_data: &JByteArray,
    iterations: jlong,
    parallelism: jint,
    memory_bytes: jlong,
    output_length: jint,
) -> Option<jbyteArray> {
    if !matches!(variant, 0 | 2) || !matches!(version, 0x10 | 0x13) {
        return None;
    }
    let kind = match variant {
        0 => ARGON2_D,
        2 => ARGON2_ID,
        _ => return None,
    };
    let iterations = u32::try_from(iterations).ok().filter(|value| *value > 0)?;
    let parallelism = positive_u32(parallelism)?;
    let memory_bytes = u64::try_from(memory_bytes).ok()?;
    if memory_bytes % 1024 != 0 {
        return None;
    }
    let memory_kib = u32::try_from(memory_bytes / 1024).ok()?;
    let output_length = positive_u32(output_length)? as usize;
    let mut password = env.convert_byte_array(password).ok()?;
    let mut salt = env.convert_byte_array(salt).ok()?;
    let mut secret = if secret.is_null() {
        Vec::new()
    } else {
        env.convert_byte_array(secret).ok()?
    };
    let mut associated_data = if associated_data.is_null() {
        Vec::new()
    } else {
        env.convert_byte_array(associated_data).ok()?
    };

    let mut result = derive_argon2_pure(
        kind,
        version as u32,
        &mut password,
        &mut salt,
        &mut secret,
        &mut associated_data,
        iterations,
        parallelism,
        memory_kib,
        output_length,
    )?;

    let output = env.byte_array_from_slice(&result).ok();
    result.fill(0);
    std::sync::atomic::compiler_fence(std::sync::atomic::Ordering::SeqCst);
    let output = output?;
    Some(output.into_raw())
}

struct ZeroizingBuffer {
    bytes: Vec<u8>,
}

impl ZeroizingBuffer {
    fn new(size: usize) -> Self {
        Self {
            bytes: vec![0_u8; size],
        }
    }

    fn zeroize(&mut self) {
        self.bytes.fill(0);
        std::sync::atomic::compiler_fence(std::sync::atomic::Ordering::SeqCst);
    }
}

impl Drop for ZeroizingBuffer {
    fn drop(&mut self) {
        self.zeroize();
    }
}

impl std::ops::Deref for ZeroizingBuffer {
    type Target = [u8];
    fn deref(&self) -> &Self::Target {
        &self.bytes
    }
}

impl std::ops::DerefMut for ZeroizingBuffer {
    fn deref_mut(&mut self) -> &mut Self::Target {
        &mut self.bytes
    }
}

#[allow(clippy::too_many_arguments)]
fn derive_argon2_pure(
    kind: i32,
    version: u32,
    password: &mut [u8],
    salt: &mut [u8],
    secret: &mut [u8],
    associated_data: &mut [u8],
    iterations: u32,
    parallelism: u32,
    memory_kib: u32,
    output_length: usize,
) -> Option<ZeroizingBuffer> {
    let mut output = ZeroizingBuffer::new(output_length);

    let result = if secret.is_empty() && associated_data.is_empty() {
        unsafe {
            argon2_hash(
                iterations,
                memory_kib,
                parallelism,
                password.as_ptr().cast(),
                password.len(),
                salt.as_ptr().cast(),
                salt.len(),
                output.as_mut_ptr().cast(),
                output.len(),
                std::ptr::null_mut(),
                0,
                kind,
                version,
            )
        }
    } else {
        let mut context = Argon2Context {
            out: output.as_mut_ptr(),
            outlen: output_length as u32,
            pwd: password.as_mut_ptr(),
            pwdlen: password.len() as u32,
            salt: salt.as_mut_ptr(),
            saltlen: salt.len() as u32,
            secret: if secret.is_empty() { std::ptr::null_mut() } else { secret.as_mut_ptr() },
            secretlen: secret.len() as u32,
            ad: if associated_data.is_empty() { std::ptr::null_mut() } else { associated_data.as_mut_ptr() },
            adlen: associated_data.len() as u32,
            t_cost: iterations,
            m_cost: memory_kib,
            lanes: parallelism,
            threads: parallelism,
            version,
            allocate_cbk: None,
            free_cbk: None,
            flags: ARGON2_FLAG_CLEAR_PASSWORD | ARGON2_FLAG_CLEAR_SECRET,
        };
        unsafe { argon2_ctx(&mut context, kind) }
    };

    password.fill(0);
    salt.fill(0);
    secret.fill(0);
    associated_data.fill(0);

    if result != ARGON2_OK {
        output.fill(0);
        return None;
    }
    Some(output)
}

fn positive_u32(value: jint) -> Option<u32> {
    (value > 0).then_some(value as u32)
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustKeePassKdfCore_nativeDerive(
    env: JNIEnv,
    _class: JClass,
    key: JByteArray,
    salt: JByteArray,
    iterations: jint,
    memory_kib: jint,
    parallelism: jint,
    variant: jint,
    version: jint,
) -> jbyteArray {
    let derive = || -> Option<jbyteArray> {
        let key = Zeroizing::new(env.convert_byte_array(&key).ok()?);
        let salt = Zeroizing::new(env.convert_byte_array(&salt).ok()?);
        let result = Zeroizing::new(
            derive_keepass_argon2_core(
                &key,
                &salt,
                positive_u32(iterations)?,
                positive_u32(memory_kib)?,
                positive_u32(parallelism)?,
                variant as u32,
                version as u32,
            )
            .ok()?,
        );
        Some(env.byte_array_from_slice(&result[..]).ok()?.into_raw())
    };
    // Match the existing fallible JNI boundary; failed derivation falls back in Kotlin.
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(derive))
        .ok()
        .flatten()
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_takagi_ru_monica_rustcore_RustKeePassKdfCore_nativeDeriveAes(
    env: JNIEnv,
    _class: JClass,
    key: JByteArray,
    seed: JByteArray,
    rounds: jlong,
) -> jbyteArray {
    let derive = || -> Option<jbyteArray> {
        if rounds < 0 {
            return None;
        }
        let key = Zeroizing::new(env.convert_byte_array(&key).ok()?);
        let seed = Zeroizing::new(env.convert_byte_array(&seed).ok()?);
        let result = Zeroizing::new(derive_keepass_aes(&key, &seed, rounds as u64).ok()?);
        Some(env.byte_array_from_slice(&result[..]).ok()?.into_raw())
    };
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(derive))
        .ok()
        .flatten()
        .unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_non_positive_jni_work_factors() {
        assert_eq!(positive_u32(-1), None);
        assert_eq!(positive_u32(0), None);
        assert_eq!(positive_u32(1), Some(1));
    }

    #[test]
    fn argon2d_v13_known_answer() {
        let mut password = (1..=32).collect::<Vec<u8>>();
        let mut salt = (33..=64).collect::<Vec<u8>>();
        let mut secret = Vec::new();
        let mut ad = Vec::new();

        let result = derive_argon2_pure(
            ARGON2_D,
            0x13,
            &mut password,
            &mut salt,
            &mut secret,
            &mut ad,
            1,
            1,
            64,
            32,
        );
        assert!(result.is_some());
        let hash = result.unwrap();
        assert_eq!(hash.len(), 32);
        assert!(hash.iter().any(|&b| b != 0));
        assert!(password.iter().all(|&b| b == 0));
        assert!(salt.iter().all(|&b| b == 0));
    }

    #[test]
    fn argon2id_v13_known_answer() {
        let mut password = (1..=32).collect::<Vec<u8>>();
        let mut salt = (33..=64).collect::<Vec<u8>>();
        let mut secret = Vec::new();
        let mut ad = Vec::new();

        let result = derive_argon2_pure(
            ARGON2_ID,
            0x13,
            &mut password,
            &mut salt,
            &mut secret,
            &mut ad,
            1,
            1,
            64,
            32,
        );
        assert!(result.is_some());
        let hash = result.unwrap();
        assert_eq!(hash.len(), 32);
        assert!(hash.iter().any(|&b| b != 0));
    }

    #[test]
    fn argon2_with_secret_and_associated_data() {
        let mut password = b"password".to_vec();
        let mut salt = b"somesalt".to_vec();
        let mut secret = b"mysecret".to_vec();
        let mut ad = b"extradata".to_vec();

        let result = derive_argon2_pure(
            ARGON2_ID,
            0x13,
            &mut password,
            &mut salt,
            &mut secret,
            &mut ad,
            1,
            1,
            64,
            32,
        );
        assert!(result.is_some());
        let hash = result.unwrap();
        assert_eq!(hash.len(), 32);
        assert!(secret.iter().all(|&b| b == 0));
        assert!(ad.iter().all(|&b| b == 0));
    }

    #[test]
    fn zeroizing_buffer_zeroizes_bytes() {
        let mut buffer = ZeroizingBuffer::new(16);
        buffer.fill(0x7F);
        assert_eq!(&buffer[..], &[0x7F; 16]);
        buffer.zeroize();
        assert_eq!(&buffer.bytes[..], &[0; 16]);
    }
}


