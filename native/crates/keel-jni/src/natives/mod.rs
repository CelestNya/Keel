//! Native method implementations and their registration table.
//!
//! The Java declarations live in `dev.keel.core.nativeio.NativeBridge`. Keep the
//! signatures in [`register`] in sync with that class; a mismatch fails loudly in
//! `JNI_OnLoad` rather than at call time.

mod quic;
mod session;
mod system;

use std::ffi::c_void;

use jni::objects::{JByteBuffer, JClass};
use jni::sys::{jboolean, jint};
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
            native!("tcpIdentity", "()[B", system::tcp_identity),
            native!("initialize", "(II)V", system::initialize),
            native!("gridTransform", "(Ljava/nio/ByteBuffer;IIZZ)I", grid_transform),
            native!("sessionCreate", "(ZIIIII)J", session::create),
            native!("sessionWrite", "(JLjava/nio/ByteBuffer;II)I", session::write),
            native!("sessionSetBandwidthLimited", "(JZ)V", session::set_bandwidth_limited),
            native!("sessionRead", "(JLjava/nio/ByteBuffer;II)I", session::read),
            native!("sessionReadChunk", "(JLjava/nio/ByteBuffer;II)I", session::read_chunk),
            native!("sessionCapabilities", "(J)I", session::capabilities),
            native!("sessionPeerAccepted", "(J)Z", session::peer_accepted),
            native!("sessionPendingWire", "(J)I", session::pending_wire),
            native!("sessionPendingApp", "(J)I", session::pending_app),
            native!("sessionDrainWire", "(JLjava/nio/ByteBuffer;II)I", session::drain_wire),
            native!("sessionDrainApp", "(JLjava/nio/ByteBuffer;II)I", session::drain_app),
            native!("sessionStats", "(J[J)V", session::stats),
            native!("sessionFree", "(J)V", session::free),
            native!(
                "quicBind",
                "(Ljava/lang/String;IIILdev/keel/core/nativeio/QuicAcceptor;)J",
                quic::bind
            ),
            native!("quicServerPort", "(J)I", quic::server_port),
            native!("quicServerClose", "(J)V", quic::server_close),
            native!(
                "quicConnect",
                "(Ljava/lang/String;ILjava/lang/String;IIILdev/keel/core/nativeio/QuicConnectionListener;)J",
                quic::connect
            ),
            native!("quicSend", "(JLjava/nio/ByteBuffer;II)Z", quic::send),
            native!("quicWriteSession", "(JJLjava/nio/ByteBuffer;IIZ)I", quic::write_session),
            native!("quicClose", "(JILjava/lang/String;)V", quic::close),
            native!("quicStats", "(J[J)Z", quic::stats),
            native!("quicFree", "(J)V", quic::free),
        ],
    )
}

extern "system" fn grid_transform(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    buffer: JByteBuffer<'_>,
    length: jint,
    bits: jint,
    light: jboolean,
    decode: jboolean,
) -> jint {
    crate::error::guard(&mut env, |env| {
        // One private scratch buffer per codec. The two halves never overlap.
        let (src, dst) = direct_slice(env, &buffer, 0, 8192)?.split_at_mut(4096);
        let length = usize::try_from(length).map_err(|_| Error::invalid("negative grid length"))?;
        let input = src
            .get(..length)
            .ok_or_else(|| Error::invalid("oversized grid"))?;
        let bits = usize::try_from(bits).map_err(|_| Error::invalid("negative grid width"))?;
        let size = keel_core::codec::grid::transform(input, dst, bits, light != 0, decode != 0);
        Ok(size.map_or(0, to_jint))
    })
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
