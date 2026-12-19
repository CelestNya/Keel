//! Error conversion at the JNI boundary.

use std::any::Any;
use std::panic::{AssertUnwindSafe, catch_unwind};

use jni::JNIEnv;
use nettest_core::quic::QuicError;
use nettest_core::session::SessionError;

use crate::jvm::EXCEPTION_CLASS;

/// Anything that can fail inside a native method.
#[derive(Debug, thiserror::Error)]
pub(crate) enum Error {
    #[error(transparent)]
    Jni(#[from] jni::errors::Error),
    #[error(transparent)]
    Session(#[from] SessionError),
    #[error(transparent)]
    Quic(#[from] QuicError),
    #[error("invalid argument: {0}")]
    InvalidArgument(String),
    #[error("native handle is null")]
    NullHandle,
    #[error("native code panicked: {0}")]
    Panic(String),
}

pub(crate) type Result<T, E = Error> = std::result::Result<T, E>;

impl Error {
    pub(crate) fn invalid(message: impl Into<String>) -> Self {
        Self::InvalidArgument(message.into())
    }
}

/// Runs the body of a native method, converting failures into a `NativeException`.
///
/// Returns `R::default()` when an exception was thrown; Java ignores the value then.
pub(crate) fn guard<'local, R: Default>(
    env: &mut JNIEnv<'local>,
    body: impl FnOnce(&mut JNIEnv<'local>) -> Result<R>,
) -> R {
    guard_or(env, R::default(), body)
}

/// Like [`guard`], with an explicit value to return after an exception.
pub(crate) fn guard_or<'local, R>(
    env: &mut JNIEnv<'local>,
    fallback: R,
    body: impl FnOnce(&mut JNIEnv<'local>) -> Result<R>,
) -> R {
    let error = match catch_unwind(AssertUnwindSafe(|| body(env))) {
        Ok(Ok(value)) => return value,
        Ok(Err(error)) => error,
        Err(payload) => Error::Panic(panic_message(payload.as_ref())),
    };
    throw(env, &error);
    fallback
}

fn throw(env: &mut JNIEnv<'_>, error: &Error) {
    if matches!(error, Error::Jni(jni::errors::Error::JavaException))
        || env.exception_check().unwrap_or(true)
    {
        // An exception is already pending and describes the failure better.
        return;
    }
    let _ = env.throw_new(EXCEPTION_CLASS, describe(error));
}

/// Renders an error together with its chain of sources.
fn describe(error: &dyn std::error::Error) -> String {
    let mut message = error.to_string();
    let mut source = error.source();
    while let Some(cause) = source {
        message.push_str(": ");
        message.push_str(&cause.to_string());
        source = cause.source();
    }
    message
}

fn panic_message(payload: &(dyn Any + Send)) -> String {
    payload
        .downcast_ref::<&str>()
        .map(ToString::to_string)
        .or_else(|| payload.downcast_ref::<String>().cloned())
        .unwrap_or_else(|| "unknown panic payload".to_owned())
}
