//! JNI bridge for `ConnectivityManager.getConnectionOwnerUid`.
//!
//! Kotlin implements `netmerge.OwnerResolver`; the engine asks it which app
//! owns a flow so one app's parallel connections are spread together.

use std::net::SocketAddr;
use std::sync::{Arc, OnceLock};

use jni::objects::{GlobalRef, JObject, JValue};
use jni::JavaVM;
use parking_lot::Mutex;

static VM: OnceLock<Arc<JavaVM>> = OnceLock::new();
static RESOLVER: Mutex<Option<GlobalRef>> = Mutex::new(None);

#[cfg(test)]
#[path = "owner_jni_tests.rs"]
mod tests;

pub fn set_resolver(env: &mut jni::JNIEnv<'_>, resolver: Option<&JObject<'_>>) {
    if let Some(vm) = env.get_java_vm().ok() {
        let _ = VM.set(Arc::new(vm));
    }
    let global = resolver
        .filter(|o| !o.is_null())
        .and_then(|o| env.new_global_ref(o).ok());
    *RESOLVER.lock() = global;
}

/// Returns the owner uid, or -1 when unknown / not available.
pub fn owner_uid(proto: i32, local: SocketAddr, remote: SocketAddr) -> i64 {
    let Some(vm) = VM.get() else {
        return -1;
    };
    let Some(resolver) = RESOLVER.lock().clone() else {
        return -1;
    };
    let Ok(mut env) = vm.attach_current_thread() else {
        return -1;
    };
    // A worker may already be attached, in which case AttachGuard does not
    // detach it. Explicitly scope every local reference to this lookup.
    let result = env.with_local_frame(8, |env| -> jni::errors::Result<i64> {
        let src = env.new_string(local.ip().to_string())?;
        let dst = env.new_string(remote.ip().to_string())?;
        env.call_method(
            resolver.as_obj(),
            "ownerUid",
            "(JLjava/lang/String;JLjava/lang/String;J)J",
            &[
                JValue::Long(proto as i64),
                JValue::Object(&src),
                JValue::Long(local.port() as i64),
                JValue::Object(&dst),
                JValue::Long(remote.port() as i64),
            ],
        )?
        .j()
    });
    match result {
        Ok(value) => value,
        Err(_) => {
            let _ = env.exception_clear();
            -1
        }
    }
}
