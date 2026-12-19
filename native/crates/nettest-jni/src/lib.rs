//! JNI bindings that expose `nettest-core` to the JVM.
//!
//! The library is loaded by `dev.nettest.core.nativeio.NativeLibrary`. During
//! [`JNI_OnLoad`] it registers every native method of `NativeBridge` explicitly via
//! `RegisterNatives` and caches all class and method IDs it will ever need. This has
//! two consequences worth knowing about:
//!
//! * No exported symbol depends on a Java package name, so relocating the Java classes
//!   only requires updating the constants in [`jvm`].
//! * Callbacks from I/O threads never call `FindClass`, which would resolve against the
//!   system class loader and miss classes loaded by a mod loader.
//!
//! Every native method runs inside [`error::guard`], which turns Rust errors and panics
//! into `NativeException`s instead of crashing the game.

mod callbacks;
mod error;
mod handle;
mod jvm;
mod logging;
mod natives;
mod runtime;

use std::ffi::c_void;
use std::panic::{AssertUnwindSafe, catch_unwind};

use jni::JavaVM;
use jni::sys::{JNI_ERR, JNI_VERSION_1_8, jint};

/// Entry point invoked by the JVM when the library is loaded.
#[unsafe(no_mangle)]
pub extern "system" fn JNI_OnLoad(vm: JavaVM, _reserved: *mut c_void) -> jint {
    match catch_unwind(AssertUnwindSafe(|| jvm::initialize(vm))) {
        Ok(Ok(())) => JNI_VERSION_1_8,
        Ok(Err(error)) => {
            eprintln!("[nettest] native initialisation failed: {error}");
            JNI_ERR
        }
        Err(_) => {
            eprintln!("[nettest] native initialisation panicked");
            JNI_ERR
        }
    }
}
