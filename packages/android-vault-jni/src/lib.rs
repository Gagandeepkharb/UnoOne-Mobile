//! Public Android bridge. All cryptographic operations use RustCrypto's Argon2id.
//! The byte layout and costs match the Android reference implementation.
use argon2::{Algorithm, Argon2, Params, Version};
use jni::{objects::{JByteArray, JObject}, sys::{jboolean, jbyteArray, jlong}, JNIEnv};
use std::{panic::{catch_unwind, AssertUnwindSafe}, sync::Mutex};
use zeroize::Zeroizing;

const WORK_KIB: u32 = 256 * 1024;
const MIN_FREE: i64 = (WORK_KIB as i64 + 128 * 1024) * 1024;
static ACTIVE: Mutex<()> = Mutex::new(());
type Error = &'static str;

fn available_bytes() -> Option<i64> {
    let memory = std::fs::read_to_string("/proc/meminfo").ok()?;
    let mut row = memory.lines().find_map(|s| s.strip_prefix("MemAvailable:"))?.split_whitespace();
    let kb = row.next()?.parse::<i64>().ok()?;
    if row.next()? != "kB" { return None; }
    kb.checked_mul(1024)
}

fn run(env: &JNIEnv, password: JByteArray, salt: JByteArray, budget: i64, low: bool)
    -> Result<jbyteArray, Error>
{
    let _slot = ACTIVE.try_lock().map_err(|_| "Vault is busy")?;
    if low || budget < MIN_FREE || available_bytes().unwrap_or(0) < MIN_FREE {
        return Err("Insufficient available memory for vault");
    }
    let bad = "Invalid vault input";
    if !(1..=4096).contains(&env.get_array_length(&password).map_err(|_| bad)?)
        || env.get_array_length(&salt).map_err(|_| bad)? != 32 {
        return Err(bad);
    }
    let secret = Zeroizing::new(env.convert_byte_array(&password).map_err(|_| bad)?);
    let nonce = env.convert_byte_array(&salt).map_err(|_| bad)?;
    let mut result = Zeroizing::new([0u8; 32]);
    let params = Params::new(WORK_KIB, 3, 4, Some(32)).map_err(|_| "Invalid vault parameters")?;
    Argon2::new(Algorithm::Argon2id, Version::V0x13, params)
        .hash_password_into(&secret, &nonce, &mut result[..]).map_err(|_| "Vault operation failed")?;
    let bytes = env.byte_array_from_slice(&result[..]).map_err(|_| "Cannot return vault result")?;
    Ok(bytes.into_raw())
}

#[no_mangle]
pub extern "system" fn Java_com_unoone_agent_vault_NativeVaultKdf_deriveNative(
    mut env: JNIEnv, _receiver: JObject, password: JByteArray, salt: JByteArray, budget: jlong, low: jboolean
) -> jbyteArray {
    let outcome = catch_unwind(AssertUnwindSafe(|| run(&env, password, salt, budget, low != 0)));
    match outcome.unwrap_or(Err("Unexpected vault failure")) {
        Ok(array) => array,
        Err(message) => {
            if !env.exception_check().unwrap_or(true) {
                let _ = env.throw_new("java/lang/IllegalStateException", message);
            }
            std::ptr::null_mut()
        }
    }
}
