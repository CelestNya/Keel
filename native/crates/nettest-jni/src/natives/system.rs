//! Library-wide natives.

use jni::JNIEnv;
use jni::objects::JClass;
use jni::sys::{jint, jstring};

use crate::error::{guard, guard_or};
use crate::{logging, runtime};

pub(super) extern "system" fn native_version(mut env: JNIEnv<'_>, _class: JClass<'_>) -> jstring {
    guard_or(&mut env, std::ptr::null_mut(), |env| {
        Ok(env.new_string(nettest_core::VERSION)?.into_raw())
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
        log::debug!("nettest native {} initialised", nettest_core::VERSION);
        Ok(())
    });
}
