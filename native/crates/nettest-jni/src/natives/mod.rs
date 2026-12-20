//! Native method implementations and their registration table.
//!
//! The Java declarations live in `dev.nettest.core.nativeio.NativeBridge`. Keep the
//! signatures in [`register`] in sync with that class; a mismatch fails loudly in
//! `JNI_OnLoad` rather than at call time.

mod quic;
mod session;
mod system;

use std::ffi::c_void;

use jni::objects::{JByteBuffer, JClass};
use jni::sys::jint;
use jni::{JNIEnv, NativeMethod};

use crate::error::{Error, Result};

macro_rules! native {
    ($name:literal, $signature:literal, $function:path) => {
        NativeMethod {
            name: $name.into(),
            sig: $signature.into(),
            fn_ptr: $function as *mut c_void,
        }
    };
}

/// Binds every native method of `NativeBridge`.
pub(crate) fn register(env: &mut JNIEnv<'_>, bridge: &JClass<'_>) -> jni::errors::Result<()> {
    env.register_native_methods(
        bridge,
        &[
            native!("nativeVersion", "()Ljava/lang/String;", system::native_version),
            native!("initialize", "(II)V", system::initialize),
            native!("sessionCreate", "(ZIIII)J", session::create),
            native!("sessionWrite", "(JLjava/nio/ByteBuffer;II)I", session::write),
            native!("sessionRead", "(JLjava/nio/ByteBuffer;II)I", session::read),
            native!("sessionPeerAccepted", "(J)Z", session::peer_accepted),
            native!("sessionPendingWire", "(J)I", session::pending_wire),
            native!("sessionPendingApp", "(J)I", session::pending_app),
            native!("sessionDrainWire", "(JLjava/nio/ByteBuffer;II)I", session::drain_wire),
            native!("sessionDrainApp", "(JLjava/nio/ByteBuffer;II)I", session::drain_app),
            native!("sessionStats", "(J[J)V", session::stats),
            native!("sessionFree", "(J)V", session::free),
            native!(
                "quicBind",
                "(Ljava/lang/String;IILdev/nettest/core/nativeio/QuicAcceptor;)J",
                quic::bind
            ),
            native!("quicServerPort", "(J)I", quic::server_port),
            native!("quicServerClose", "(J)V", quic::server_close),
            native!(
                "quicConnect",
                "(Ljava/lang/String;ILjava/lang/String;IILdev/nettest/core/nativeio/QuicConnectionListener;)J",
                quic::connect
            ),
            native!("quicSend", "(JLjava/nio/ByteBuffer;II)V", quic::send),
            native!("quicClose", "(JILjava/lang/String;)V", quic::close),
            native!("quicStats", "(J[J)V", quic::stats),
            native!("quicFree", "(J)V", quic::free),
        ],
    )
}

/// Views `length` bytes at `offset` of a direct `ByteBuffer`.
///
/// The slice must not outlive the native call: Java keeps the buffer reachable only
/// for that long.
fn direct_slice<'a>(
    env: &JNIEnv<'_>,
    buffer: &JByteBuffer<'_>,
    offset: jint,
    length: jint,
) -> Result<&'a mut [u8]> {
    let offset = usize::try_from(offset).map_err(|_| Error::invalid("negative offset"))?;
    let length = usize::try_from(length).map_err(|_| Error::invalid("negative length"))?;
    if length == 0 {
        return Ok(&mut []);
    }
    let capacity = env.get_direct_buffer_capacity(buffer)?;
    if offset.checked_add(length).is_none_or(|end| end > capacity) {
        return Err(Error::invalid(format!(
            "range {offset}+{length} exceeds buffer capacity {capacity}"
        )));
    }
    let address = env.get_direct_buffer_address(buffer)?;
    // SAFETY: the range was bounds-checked against the buffer's capacity above, and the
    // buffer stays alive while the calling native method runs.
    Ok(unsafe { std::slice::from_raw_parts_mut(address.add(offset), length) })
}

/// Converts a byte count to a Java `int`, saturating at `Integer.MAX_VALUE`.
fn to_jint(value: usize) -> jint {
    jint::try_from(value).unwrap_or(jint::MAX)
}
