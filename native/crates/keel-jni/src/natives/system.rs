//! Library-wide natives.

use jni::JNIEnv;
use jni::objects::JClass;
use jni::sys::{jbyteArray, jint, jstring};

use crate::error::{guard, guard_or};
use crate::{logging, runtime};

/// JSSE uses the same ephemeral certificate generator as our QUIC listener.
pub(super) extern "system" fn tcp_identity(mut env: JNIEnv<'_>, _class: JClass<'_>) -> jbyteArray {
    guard_or(&mut env, std::ptr::null_mut(), |env| {
        let pair = rcgen::generate_simple_self_signed(vec!["keel.invalid".to_owned()])
            .map_err(|e| crate::error::Error::invalid(e.to_string()))?;
        let mut bytes = pair.cert.der().to_vec();
        bytes.extend_from_slice(pair.signing_key.serialized_der());
        let result = env.byte_array_from_slice(&bytes);
        bytes.fill(0);
        Ok(result?.into_raw())
    })
}

pub(super) extern "system" fn native_version(mut env: JNIEnv<'_>, _class: JClass<'_>) -> jstring {
    guard_or(&mut env, std::ptr::null_mut(), |env| {
        Ok(env.new_string(keel_core::VERSION)?.into_raw())
    })
}

pub(super) extern "system" fn initialize(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    log_level: jint,
    io_threads: jint,
) {
    guard(&mut env, |_| {
        logging::install(log_level);
        runtime::initialize(usize::try_from(io_threads).unwrap_or(1))?;
        log::debug!("keel native {} initialised", keel_core::VERSION);
        Ok(())
    });
}
