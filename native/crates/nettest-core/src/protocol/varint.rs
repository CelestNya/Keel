//! Minecraft-compatible unsigned LEB128 VarInts (at most five bytes, 32-bit payload).

use bytes::BufMut;

use super::ProtocolError;

/// The maximum number of bytes a 32-bit VarInt can occupy.
pub const MAX_LEN: usize = 5;

/// Returns the number of bytes [`put`] will write for `value`.
#[must_use]
pub const fn encoded_len(value: u32) -> usize {
    match value {
        0..=0x7F => 1,
        0x80..=0x3FFF => 2,
        0x4000..=0x1F_FFFF => 3,
        0x20_0000..=0x0FFF_FFFF => 4,
        _ => 5,
    }
}

/// Appends `value` to `buf` as a VarInt.
pub fn put(buf: &mut impl BufMut, mut value: u32) {
    while value >= 0x80 {
        // Truncation is the point: we emit the low seven bits with the continuation flag.
        #[allow(clippy::cast_possible_truncation)]
        buf.put_u8((value as u8 & 0x7F) | 0x80);
        value >>= 7;
    }
    #[allow(clippy::cast_possible_truncation)]
    buf.put_u8(value as u8);
}

/// Decodes a VarInt from the start of `src`.
///
/// Returns `Ok(None)` when `src` ends before the VarInt is complete, otherwise the
/// decoded value together with the number of bytes it occupied.
///
/// # Errors
///
/// Returns [`ProtocolError::VarIntTooLong`] if the encoding exceeds five bytes or
/// does not fit into 32 bits.
pub fn decode(src: &[u8]) -> Result<Option<(u32, usize)>, ProtocolError> {
    let mut value = 0u32;
    for (index, &byte) in src.iter().take(MAX_LEN).enumerate() {
        if index == MAX_LEN - 1 && byte > 0x0F {
            return Err(ProtocolError::VarIntTooLong);
        }
        value |= u32::from(byte & 0x7F) << (7 * index);
        if byte & 0x80 == 0 {
            return Ok(Some((value, index + 1)));
        }
    }
    if src.len() >= MAX_LEN {
        Err(ProtocolError::VarIntTooLong)
    } else {
        Ok(None)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn encode(value: u32) -> Vec<u8> {
        let mut buf = Vec::new();
        put(&mut buf, value);
        buf
    }

    #[test]
    fn round_trips_boundary_values() {
        for value in [
            0,
            1,
            127,
            128,
            255,
            16_383,
            16_384,
            2_097_151,
            2_097_152,
            u32::MAX,
        ] {
            let bytes = encode(value);
            assert_eq!(bytes.len(), encoded_len(value), "length of {value}");
            assert_eq!(
                decode(&bytes),
                Ok(Some((value, bytes.len()))),
                "value {value}"
            );
        }
    }

    #[test]
    fn matches_minecraft_reference_encoding() {
        assert_eq!(encode(25_565), [0xDD, 0xC7, 0x01]);
        assert_eq!(encode(u32::MAX), [0xFF, 0xFF, 0xFF, 0xFF, 0x0F]);
    }

    #[test]
    fn reports_incomplete_input() {
        assert_eq!(decode(&[]), Ok(None));
        assert_eq!(decode(&[0x80, 0x80]), Ok(None));
    }

    #[test]
    fn rejects_overlong_encodings() {
        assert_eq!(decode(&[0x80; 5]), Err(ProtocolError::VarIntTooLong));
        assert_eq!(
            decode(&[0xFF, 0xFF, 0xFF, 0xFF, 0x1F]),
            Err(ProtocolError::VarIntTooLong)
        );
    }
}
