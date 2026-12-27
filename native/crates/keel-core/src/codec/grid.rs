//! Stateless spatial coding for one packed block palette or nibble light layer.
//! Packet headers, the density heuristic and dictionary ownership stay in Netty.

const CELLS: usize = 4096;
const PLANE: usize = 256;
const DIAGONAL: usize = 24 * 8;
const GRADIENT: usize = DIAGONAL + 24;
const REPEAT_ROW: usize = GRADIENT + 16;
const TREE: usize = REPEAT_ROW + 1;

// Counts are rescaled at 128. For n = width * zeros < 2^39 and 2 <= d < 128,
// rounding 2^64 / d up adds less than 2^-25 to n / d. The next integer is
// at least 1/d away, so the high half of the product is the exact quotient.
const RECIPROCAL: [u64; 128] = {
    let mut table = [0; 128];
    let mut d = 2;
    while d < table.len() {
        table[d] = u64::MAX / d as u64 + 1;
        d += 1;
    }
    table
};

#[inline(always)]
fn scaled_width(width: u32, zeros: u8, total: u8) -> u32 {
    let product = u64::from(width) * u64::from(zeros);
    let reciprocal = RECIPROCAL[usize::from(total)];
    // zeros < total, so the result is smaller than width (or zero).
    #[allow(clippy::cast_possible_truncation)]
    let result = ((u128::from(product) * u128::from(reciprocal)) >> 64) as u32;
    result
}

// Specialize the same sequence of binary decisions for reading and writing.
struct Coder<'a, const READ: bool> {
    low: u32,
    high: u32,
    code: u32,
    counts: [(u8, u8); TREE + 128],
    input: &'a [u8],
    output: &'a mut [u8],
    pos: usize,
}

impl<const READ: bool> Coder<'_, READ> {
    #[inline(always)]
    fn bit(&mut self, context: usize, value: bool) -> Option<bool> {
        let (zeros, total) = &mut self.counts[context];
        let split = self.low + scaled_width(self.high - self.low, *zeros, *total);
        let one = if READ { self.code > split } else { value };
        *total += 2;
        if one {
            self.low = split + 1;
        } else {
            self.high = split;
            *zeros += 2;
        }
        if *total >= 128 {
            let ones = *total - *zeros;
            *zeros = zeros.div_ceil(2);
            *total = *zeros + ones.div_ceil(2);
        }
        while self.low ^ self.high < 1 << 24 {
            if READ {
                self.code = (self.code << 8) | u32::from(*self.input.get(self.pos)?);
            } else {
                *self.output.get_mut(self.pos)? = self.low.to_be_bytes()[0];
            }
            self.pos += 1;
            self.low <<= 8;
            self.high = (self.high << 8) | 255;
        }
        Some(one)
    }

    #[inline]
    fn symbol<const LIGHT: bool>(
        &mut self,
        history: &[u8; PLANE + CELLS],
        i: usize,
        bits: usize,
        value: u8,
    ) -> Option<u8> {
        // At row and plane boundaries prefer a real neighbour over a wrapped one.
        let mut y = history[i - PLANE];
        let z = if i & 240 == 0 { y } else { history[i - 16] };
        let x = if i & 15 == 0 { z } else { history[i - 1] };
        if i < 2 * PLANE {
            y = z;
        }
        let mask = usize::from(x == z) | (usize::from(x == y) << 1) | (usize::from(z == y) << 2);
        let group = if LIGHT {
            match x {
                0 => 0,
                15 => 1,
                _ if x < y => 2,
                _ => 3,
            }
        } else {
            x.min(7)
        };
        let ctx = 24 * usize::from(group) + mask;
        if self.bit(ctx, value == x)? {
            return Some(x);
        }
        if z != x && self.bit(ctx + 8, value == z)? {
            return Some(z);
        }
        if y != x && y != z && self.bit(ctx + 16, value == y)? {
            return Some(y);
        }
        let novel = |a| a != x && a != y && a != z;
        if LIGHT {
            let max = x.max(z).max(y);
            if max > 0 && novel(max - 1) && self.bit(GRADIENT + mask, value == max - 1)? {
                return Some(max - 1);
            }
            if max < 15 && self.bit(GRADIENT + 8 + mask, value == max + 1)? {
                return Some(max + 1);
            }
        }
        let diagonal = history[i - 17];
        if novel(diagonal) && self.bit(DIAGONAL + mask, value == diagonal)? {
            return Some(diagonal);
        }
        if LIGHT && i >= 2 * PLANE {
            let below_x = history[i - PLANE - 1];
            let below_z = history[i - PLANE - 16];
            if novel(below_x) && self.bit(DIAGONAL + 8 + mask, value == below_x)? {
                return Some(below_x);
            }
            if novel(below_z) && self.bit(DIAGONAL + 16 + mask, value == below_z)? {
                return Some(below_z);
            }
        }
        let mut prefix = 1u8;
        for shift in (0..bits).rev() {
            let bit = self.bit(TREE + usize::from(prefix), value & (1 << shift) != 0)?;
            prefix = (prefix << 1) | u8::from(bit);
        }
        Some(prefix - (1 << bits))
    }
}

fn run<const READ: bool, const LIGHT: bool>(
    input: &[u8],
    output: &mut [u8],
    bits: usize,
    size: usize,
) -> Option<usize> {
    let mut history = [0u8; PLANE + CELLS];
    let mut coder = Coder::<READ> {
        low: 0,
        high: u32::MAX,
        counts: [(1, 2); TREE + 128],
        input,
        output,
        pos: if READ { 4 } else { 0 },
        code: if READ {
            u32::from_be_bytes(input.get(..4)?.try_into().ok()?)
        } else {
            0
        },
    };
    let mut i = PLANE;
    let per_word = 64 / bits;
    let mask = (1 << bits) - 1;
    for pos in (0..size).step_by(8) {
        let mut word = if READ {
            0
        } else {
            let bytes = input[pos..pos + 8].try_into().ok()?;
            if LIGHT {
                u64::from_le_bytes(bytes)
            } else {
                u64::from_be_bytes(bytes)
            }
        };
        // In light layers one word covers an entire row, low nibble first.
        if LIGHT && i >= 2 * PLANE && history[i - 16..i] == history[i - PLANE..i - PLANE + 16] {
            let repeat = !READ && input[pos..pos + 8] == input[pos - 8..pos];
            if coder.bit(REPEAT_ROW, repeat)? {
                history.copy_within(i - 16..i, i);
                i += 16;
                if READ {
                    coder.output.copy_within(pos - 8..pos, pos);
                }
                continue;
            }
        }
        let end = (i + per_word).min(history.len());
        let mut shift = 0;
        while i < end {
            let value = coder.symbol::<LIGHT>(&history, i, bits, word.to_le_bytes()[0] & mask)?;
            history[i] = value;
            if READ {
                word |= u64::from(value) << shift;
                shift += bits;
            } else {
                word >>= bits;
            }
            i += 1;
        }
        if READ {
            let bytes = if LIGHT {
                word.to_le_bytes()
            } else {
                word.to_be_bytes()
            };
            coder.output[pos..pos + 8].copy_from_slice(&bytes);
        } else if word != 0 || coder.pos >= size * 3 / 4 {
            // Nonzero padding cannot be reconstructed, even on the last word.
            return None;
        }
    }
    if READ {
        return (coder.code == coder.low && coder.pos == input.len()).then_some(size);
    }
    // Include the four-byte terminator and the outer four-byte grid header.
    if coder.pos + 8 > size * 3 / 4 {
        return None;
    }
    coder.output[coder.pos..coder.pos + 4].copy_from_slice(&coder.low.to_be_bytes());
    Some(coder.pos + 4)
}

/// Transform one packed grid, excluding its header and opaque prefix/suffix.
/// Returns the output length, or `None` for an unsuitable literal on encode
/// or a malformed stream on decode. Output must fit the uncompressed grid.
pub fn transform(
    input: &[u8],
    output: &mut [u8],
    bits: usize,
    light: bool,
    decode: bool,
) -> Option<usize> {
    if !(4..=7).contains(&bits) || light && bits != 4 {
        return None;
    }
    let size = CELLS.div_ceil(64 / bits) * 8;
    if output.len() < size
        || (decode && input.len() >= size - 4)
        || (!decode && input.len() != size)
    {
        return None;
    }
    match (decode, light) {
        (false, false) => run::<false, false>(input, output, bits, size),
        (false, true) => run::<false, true>(input, output, bits, size),
        (true, false) => run::<true, false>(input, output, bits, size),
        (true, true) => run::<true, true>(input, output, bits, size),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn split_matches_division_for_all_model_counts() {
        for total in 2..128u8 {
            for zeros in 1..total {
                let check = |width: u32| {
                    let expected = u64::from(width) * u64::from(zeros) / u64::from(total);
                    assert_eq!(u64::from(scaled_width(width, zeros, total)), expected);
                };
                // Sweep every remainder at both ends of the 32-bit range.
                for offset in 0..u32::from(total) {
                    check(offset);
                    check(u32::MAX - offset);
                }
                check(1 << 31);
                check(0x1234_5678);
            }
        }
    }

    #[test]
    fn grids_require_exact_lengths_and_canonical_termination() {
        for (bits, light) in [(4, true), (4, false), (5, false), (6, false), (7, false)] {
            let size = CELLS.div_ceil(64 / bits) * 8;
            let mut raw = vec![0; size];
            let mut packed = vec![0; size];
            let mut restored = vec![255; size];
            let n = transform(&raw, &mut packed, bits, light, false).expect("flat grid");
            assert_eq!(
                transform(&packed[..n], &mut restored, bits, light, true),
                Some(size)
            );
            assert_eq!(raw, restored);
            for length in [0, 3, n - 1, n + 1, size] {
                assert_eq!(
                    transform(&packed[..length], &mut restored, bits, light, true),
                    None
                );
            }
            packed[n - 1] ^= 1;
            assert_eq!(
                transform(&packed[..n], &mut restored, bits, light, true),
                None
            );
            assert_eq!(transform(&raw[1..], &mut packed, bits, light, false), None);
            assert_eq!(transform(&raw, &mut packed[1..], bits, light, false), None);
            if bits > 4 {
                raw[0] = 128;
                assert_eq!(transform(&raw, &mut packed, bits, light, false), None);
            }
        }
    }

    #[test]
    fn rejects_invalid_grid_shapes_before_indexing() {
        let mut output = [0; 4096];
        for bits in [0, 3, 8, usize::MAX] {
            assert_eq!(transform(&[], &mut output, bits, false, true), None);
        }
        assert_eq!(transform(&[0; 2736], &mut output, 5, true, false), None);
    }
}
