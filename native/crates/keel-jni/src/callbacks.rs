//! Adapters that implement transport callbacks by calling Java objects.

use std::sync::Arc;

use jni::JNIEnv;
use jni::objects::{GlobalRef, JObject, JValue};
use jni::signature::{Primitive, ReturnType};
use keel_core::quic::{AcceptHandler, CloseReason, ConnectionEvents, QuicConnection};

use crate::error::Result;
use crate::{handle, jvm};

/// Calls a `dev.keel.core.nativeio.QuicConnectionListener`.
#[derive(Debug)]
pub(crate) struct JavaConnectionListener {
    listener: GlobalRef,
}

impl JavaConnectionListener {
    pub(crate) fn new(env: &JNIEnv<'_>, listener: &JObject<'_>) -> Result<Self> {
        if listener.is_null() {
            return Err(crate::error::Error::invalid("listener must not be null"));
        }
        Ok(Self {
            listener: env.new_global_ref(listener)?,
        })
    }

    fn call(&self, method: impl FnOnce(&jvm::Jvm) -> jni::objects::JMethodID, args: Args<'_>) {
        let Some(jvm) = jvm::get() else { return };
        let method = method(jvm);
        jvm.with_env(|env| {
            let value = match args {
                Args::None => None,
                Args::Data(data) => {
                    // SAFETY: the buffer only lives for the duration of the call, during
                    // which `data` stays borrowed. Java is documented not to retain it.
                    let buffer = unsafe {
                        env.new_direct_byte_buffer(data.as_ptr().cast_mut(), data.len())?
                    };
                    Some(JObject::from(buffer))
                }
                Args::Text(text) => Some(JObject::from(env.new_string(text)?)),
            };
            let jni_args: Vec<_> = value
                .iter()
                .map(|object| JValue::Object(object).as_jni())
                .collect();
            // SAFETY: method IDs were resolved against the listener interface with
            // signatures matching the arguments built above.
            unsafe {
                env.call_method_unchecked(
                    &self.listener,
                    method,
                    ReturnType::Primitive(Primitive::Void),
                    &jni_args,
                )?;
            }
            Ok(())
        });
    }
}

enum Args<'a> {
    None,
    Data(&'a [u8]),
    Text(String),
}

impl ConnectionEvents for JavaConnectionListener {
    fn on_connected(&self) {
        self.call(|jvm| jvm.on_connected, Args::None);
    }

    fn on_writable(&self) {
        self.call(|jvm| jvm.on_writable, Args::None);
    }

    fn on_data(&self, data: &[u8]) {
        self.call(|jvm| jvm.on_data, Args::Data(data));
    }

    fn on_closed(&self, reason: &CloseReason) {
        self.call(|jvm| jvm.on_closed, Args::Text(reason.to_string()));
    }
}

/// Calls a `dev.keel.core.nativeio.QuicAcceptor`.
#[derive(Debug)]
pub(crate) struct JavaAcceptor {
    acceptor: GlobalRef,
}

impl JavaAcceptor {
    pub(crate) fn new(env: &JNIEnv<'_>, acceptor: &JObject<'_>) -> Result<Self> {
        if acceptor.is_null() {
            return Err(crate::error::Error::invalid("acceptor must not be null"));
        }
        Ok(Self {
            acceptor: env.new_global_ref(acceptor)?,
        })
    }
}

impl AcceptHandler for JavaAcceptor {
    fn on_accept(&self, connection: Arc<QuicConnection>) -> Option<Arc<dyn ConnectionEvents>> {
        let jvm = jvm::get()?;
        let remote = connection.remote_address();
        // Ownership of this handle passes to Java, which frees it with `quicFree`.
        let raw = handle::into_raw(connection);
        let mut accepted = None;
        jvm.with_env(|env| {
            let host = env.new_string(remote.ip().to_canonical().to_string())?;
            // SAFETY: `on_accept` was resolved against the acceptor interface with the
            // signature `(JLjava/lang/String;I)L...QuicConnectionListener;`.
            let listener = unsafe {
                env.call_method_unchecked(
                    &self.acceptor,
                    jvm.on_accept,
                    ReturnType::Object,
                    &[
                        JValue::Long(raw).as_jni(),
                        JValue::Object(&host).as_jni(),
                        JValue::Int(i32::from(remote.port())).as_jni(),
                    ],
                )?
                .l()?
            };
            if !listener.is_null() {
                accepted = Some(env.new_global_ref(&listener)?);
            }
            Ok(())
        });
        match accepted {
            Some(listener) => Some(Arc::new(JavaConnectionListener { listener })),
            None => {
                // Java refused (or threw): it did not take ownership of the handle.
                // SAFETY: `raw` came from `into_raw` above and was not handed out.
                unsafe { handle::drop_raw::<Arc<QuicConnection>>(raw) };
                None
            }
        }
    }
}
