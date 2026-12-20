//! Process-wide JVM handle and cached class/method IDs.

use std::sync::OnceLock;

use jni::objects::{GlobalRef, JClass, JMethodID, JStaticMethodID};
use jni::{JNIEnv, JavaVM};

/// Java class declaring the native methods.
pub(crate) const BRIDGE_CLASS: &str = "dev/keel/core/nativeio/NativeBridge";
/// Exception thrown for every native failure.
pub(crate) const EXCEPTION_CLASS: &str = "dev/keel/core/nativeio/NativeException";
const CONNECTION_LISTENER_CLASS: &str = "dev/keel/core/nativeio/QuicConnectionListener";
const ACCEPTOR_CLASS: &str = "dev/keel/core/nativeio/QuicAcceptor";

/// Everything native code needs to call back into Java.
pub(crate) struct Jvm {
    vm: JavaVM,
    pub(crate) bridge: GlobalRef,
    pub(crate) log: JStaticMethodID,
    pub(crate) on_writable: JMethodID,
    pub(crate) on_connected: JMethodID,
    pub(crate) on_data: JMethodID,
    pub(crate) on_closed: JMethodID,
    pub(crate) on_accept: JMethodID,
}

impl std::fmt::Debug for Jvm {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Jvm").finish_non_exhaustive()
    }
}

static JVM: OnceLock<Jvm> = OnceLock::new();

/// Returns the cached JVM state, or `None` before `JNI_OnLoad` completed.
pub(crate) fn get() -> Option<&'static Jvm> {
    JVM.get()
}

/// Registers natives and caches IDs. Called once from `JNI_OnLoad`.
pub(crate) fn initialize(vm: JavaVM) -> jni::errors::Result<()> {
    let mut env = vm.get_env()?;
    let bridge = env.find_class(BRIDGE_CLASS)?;
    crate::natives::register(&mut env, &bridge)?;

    let listener = env.find_class(CONNECTION_LISTENER_CLASS)?;
    let acceptor = env.find_class(ACCEPTOR_CLASS)?;
    let state = Jvm {
        log: env.get_static_method_id(
            &bridge,
            "log",
            "(ILjava/lang/String;Ljava/lang/String;)V",
        )?,
        on_writable: env.get_method_id(&listener, "onWritable", "()V")?,
        on_connected: env.get_method_id(&listener, "onConnected", "()V")?,
        on_data: env.get_method_id(&listener, "onData", "(Ljava/nio/ByteBuffer;)V")?,
        on_closed: env.get_method_id(&listener, "onClosed", "(Ljava/lang/String;)V")?,
        on_accept: env.get_method_id(
            &acceptor,
            "onAccept",
            "(JLjava/lang/String;I)Ldev/keel/core/nativeio/QuicConnectionListener;",
        )?,
        bridge: env.new_global_ref(&bridge)?,
        vm,
    };
    // A second load in another class loader fails in Java before reaching this point.
    let _ = JVM.set(state);
    Ok(())
}

impl Jvm {
    /// The bridge class as a `JClass` reference.
    pub(crate) fn bridge_class(&self) -> &JClass<'static> {
        <&JClass<'static>>::from(self.bridge.as_obj())
    }

    /// Runs `f` with an environment attached to the current thread.
    ///
    /// Native I/O threads are attached as daemons once and stay attached, so `f` runs
    /// inside a local frame to keep their local reference tables from growing. A Java
    /// exception thrown by a callback is reported and cleared; it never propagates
    /// into the transport.
    pub(crate) fn with_env<F>(&self, f: F)
    where
        F: FnOnce(&mut JNIEnv<'_>) -> jni::errors::Result<()>,
    {
        let mut env = match self.vm.attach_current_thread_as_daemon() {
            Ok(env) => env,
            Err(error) => {
                eprintln!("[keel] failed to attach native thread: {error}");
                return;
            }
        };
        if env.exception_check().unwrap_or(true) {
            // Calling into Java with a pending exception is undefined behaviour.
            return;
        }
        let result = env.with_local_frame(8, |env| f(env));
        if env.exception_check().unwrap_or(false) {
            let _ = env.exception_describe();
            let _ = env.exception_clear();
        } else if let Err(error) = result {
            eprintln!("[keel] JNI callback failed: {error}");
        }
    }
}
