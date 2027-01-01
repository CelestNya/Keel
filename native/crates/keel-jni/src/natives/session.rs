//! Natives backing `dev.keel.core.nativeio.NativeSession`.

use jni::JNIEnv;
use jni::objects::{JByteBuffer, JClass, JLongArray};
use jni::sys::{jboolean, jint, jlong};
use keel_core::codec::CodecParams;
use keel_core::session::{Role, Session, SessionConfig};

use super::{direct_slice, to_jint};
use crate::error::{Error, Result, guard};
use crate::handle;

/// Mirrors `CodecSettings.Algorithm` ordinals.
fn codec_params(algorithm: jint, level: jint, window_log: jint) -> Result<CodecParams> {
    let narrow = |value: jint, name: &str| {
        i8::try_from(value).map_err(|_| Error::invalid(format!("{name} out of range: {value}")))
    };
    match algorithm {
        0 => Ok(CodecParams::Identity),
        1 => Ok(CodecParams::Zstd {
            level: narrow(level, "level")?,
            window_log: narrow(window_log, "window log")?.unsigned_abs(),
        }),
        other => Err(Error::invalid(format!("unknown codec algorithm {other}"))),
    }
}

/// # Safety
/// `handle` must be a live session handle confined to the calling thread.
unsafe fn session<'a>(handle: jlong) -> Result<&'a mut Session> {
    // SAFETY: forwarded from the caller.
    unsafe { handle::as_mut::<Session>(handle) }
}

pub(super) extern "system" fn create(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    server: jboolean,
    algorithm: jint,
    level: jint,
    window_log: jint,
    max_peer_window_log: jint,
    capabilities: jint,
) -> jlong {
    guard(&mut env, |_| {
        let role = if server != 0 {
            Role::Server
        } else {
            Role::Client
        };
        let config = SessionConfig {
            capabilities: u32::from_ne_bytes(capabilities.to_ne_bytes()),
            codec: codec_params(algorithm, level, window_log)?,
            max_peer_window_log: u8::try_from(max_peer_window_log)
                .map_err(|_| Error::invalid("max peer window log out of range"))?,
        };
        Ok(handle::into_raw(Session::new(role, config)?))
    })
}

pub(super) extern "system" fn set_bandwidth_limited(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    limited: jboolean,
) {
    guard(&mut env, |_| {
        // SAFETY: Java confines sessions to their channel's event loop.
        unsafe { session(handle)? }.set_bandwidth_limited(limited != 0);
        Ok(())
    });
}

pub(super) extern "system" fn write(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    src: JByteBuffer<'_>,
    offset: jint,
    length: jint,
) -> jint {
    guard(&mut env, |env| {
        // SAFETY: Java confines sessions to their channel's event loop.
        let session = unsafe { session(handle)? };
        session.write(direct_slice(env, &src, offset, length)?)?;
        Ok(to_jint(session.wire().len()))
    })
}

pub(super) extern "system" fn read(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    src: JByteBuffer<'_>,
    offset: jint,
    length: jint,
) -> jint {
    guard(&mut env, |env| {
        // SAFETY: Java confines sessions to their channel's event loop.
        let session = unsafe { session(handle)? };
        session.read(direct_slice(env, &src, offset, length)?)?;
        Ok(to_jint(session.app().len()))
    })
}

/// A negative result leaves that many input bytes with the caller. The common
/// case returns the output count without a second JNI call.
pub(super) extern "system" fn read_chunk(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    src: JByteBuffer<'_>,
    offset: jint,
    length: jint,
) -> jint {
    guard(&mut env, |env| {
        // SAFETY: Java confines sessions to their channel's event loop.
        let session = unsafe { session(handle)? };
        let input = direct_slice(env, &src, offset, length)?;
        let n = session.read_chunk(input)?;
        if n < input.len() {
            return Ok(-to_jint(input.len() - n));
        }
        Ok(to_jint(session.app().len()))
    })
}

pub(super) extern "system" fn capabilities(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) -> jint {
    guard(&mut env, |_| {
        // SAFETY: Java confines sessions to their channel's event loop.
        Ok(jint::from_ne_bytes(
            unsafe { session(handle)? }.capabilities().to_ne_bytes(),
        ))
    })
}

pub(super) extern "system" fn peer_accepted(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) -> jboolean {
    guard(&mut env, |_| {
        // SAFETY: Java confines sessions to their channel's event loop.
        Ok(jboolean::from(unsafe { session(handle)? }.peer_accepted()))
    })
}

pub(super) extern "system" fn pending_wire(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) -> jint {
    guard(&mut env, |_| {
        // SAFETY: Java confines sessions to their channel's event loop.
        let session = unsafe { session(handle)? };
        Ok(to_jint(session.wire().len()))
    })
}

pub(super) extern "system" fn pending_app(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) -> jint {
    guard(&mut env, |_| {
        // SAFETY: Java confines sessions to their channel's event loop.
        let session = unsafe { session(handle)? };
        Ok(to_jint(session.app().len()))
    })
}

pub(super) extern "system" fn drain_wire(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    dst: JByteBuffer<'_>,
    offset: jint,
    length: jint,
) -> jint {
    guard(&mut env, |env| {
        // SAFETY: Java confines sessions to their channel's event loop.
        let session = unsafe { session(handle)? };
        Ok(to_jint(
            session
                .wire()
                .drain_into(direct_slice(env, &dst, offset, length)?),
        ))
    })
}

pub(super) extern "system" fn drain_app(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    dst: JByteBuffer<'_>,
    offset: jint,
    length: jint,
) -> jint {
    guard(&mut env, |env| {
        // SAFETY: Java confines sessions to their channel's event loop.
        let session = unsafe { session(handle)? };
        Ok(to_jint(
            session
                .app()
                .drain_into(direct_slice(env, &dst, offset, length)?),
        ))
    })
}

pub(super) extern "system" fn stats(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    out: JLongArray<'_>,
) {
    guard(&mut env, |env| {
        // SAFETY: Java confines sessions to their channel's event loop.
        let stats = unsafe { session(handle)? }.stats();
        let values = [
            stats.app_bytes_out,
            stats.wire_bytes_out,
            stats.app_bytes_in,
            stats.wire_bytes_in,
        ]
        .map(|value| jlong::try_from(value).unwrap_or(jlong::MAX));
        env.set_long_array_region(&out, 0, &values)?;
        Ok(())
    });
}

pub(super) extern "system" fn free(_env: JNIEnv<'_>, _class: JClass<'_>, handle: jlong) {
    // SAFETY: Java frees each session handle exactly once.
    unsafe { handle::drop_raw::<Session>(handle) };
}
