//! Parsers for human-friendly command-line values.

use std::time::Duration;

/// Parses a duration such as `50ms`, `1.5s`, `200us` or `2m`. Plain numbers are milliseconds.
///
/// # Errors
///
/// Returns a message describing the invalid input.
pub fn duration(text: &str) -> Result<Duration, String> {
    let (number, unit) = split_unit(text);
    let value: f64 = number
        .parse()
        .map_err(|_| format!("invalid duration: {text}"))?;
    let seconds = match unit {
        "" | "ms" => value / 1000.0,
        "us" => value / 1_000_000.0,
        "s" => value,
        "m" => value * 60.0,
        _ => return Err(format!("unknown duration unit in {text}")),
    };
    Duration::try_from_secs_f64(seconds).map_err(|_| format!("invalid duration: {text}"))
}

/// Parses a byte size such as `256KiB`, `64k`, `1MB` or `1500`.
///
/// Decimal (`kB`, `MB`) and binary (`KiB`, `MiB`, `k`, `m`) units are accepted.
///
/// # Errors
///
/// Returns a message describing the invalid input.
pub fn size(text: &str) -> Result<u64, String> {
    let (number, unit) = split_unit(text);
    let value: f64 = number
        .parse()
        .map_err(|_| format!("invalid size: {text}"))?;
    let factor = match unit.to_ascii_lowercase().as_str() {
        "" | "b" => 1.0,
        "kb" => 1e3,
        "mb" => 1e6,
        "gb" => 1e9,
        "k" | "kib" => 1024.0,
        "m" | "mib" => 1024.0 * 1024.0,
        "g" | "gib" => 1024.0 * 1024.0 * 1024.0,
        _ => return Err(format!("unknown size unit in {text}")),
    };
    to_u64(value * factor).ok_or_else(|| format!("invalid size: {text}"))
}

/// Parses a bandwidth into bytes per second: `10mbit`, `512kbit`, `2MB` (per second) or
/// a plain number of bytes per second.
///
/// # Errors
///
/// Returns a message describing the invalid input.
pub fn bandwidth(text: &str) -> Result<u64, String> {
    let lower = text.to_ascii_lowercase();
    let lower = lower.strip_suffix("/s").unwrap_or(&lower);
    let bits = [("gbit", 1e9), ("mbit", 1e6), ("kbit", 1e3), ("bit", 1.0)];
    for (suffix, factor) in bits {
        if let Some(number) = lower.strip_suffix(suffix) {
            let value: f64 = number
                .parse()
                .map_err(|_| format!("invalid bandwidth: {text}"))?;
            return to_u64(value * factor / 8.0)
                .filter(|&rate| rate > 0)
                .ok_or_else(|| format!("invalid bandwidth: {text}"));
        }
    }
    size(lower).and_then(|rate| {
        if rate == 0 {
            Err(format!("invalid bandwidth: {text}"))
        } else {
            Ok(rate)
        }
    })
}

/// Parses a probability given as `2%` or `0.02`.
///
/// # Errors
///
/// Returns a message if the value is not between 0 and 1.
pub fn probability(text: &str) -> Result<f64, String> {
    let value = match text.strip_suffix('%') {
        Some(percent) => percent.parse::<f64>().map(|value| value / 100.0),
        None => text.parse::<f64>(),
    }
    .map_err(|_| format!("invalid probability: {text}"))?;
    if (0.0..=1.0).contains(&value) {
        Ok(value)
    } else {
        Err(format!("probability out of range: {text}"))
    }
}

fn split_unit(text: &str) -> (&str, &str) {
    let text = text.trim();
    let split = text
        .find(|c: char| !(c.is_ascii_digit() || c == '.'))
        .unwrap_or(text.len());
    text.split_at(split)
}

#[allow(clippy::cast_possible_truncation, clippy::cast_sign_loss)]
fn to_u64(value: f64) -> Option<u64> {
    (value.is_finite() && value >= 0.0 && value < u64::MAX as f64).then(|| value.round() as u64)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn durations() {
        assert_eq!(duration("50ms"), Ok(Duration::from_millis(50)));
        assert_eq!(duration("1.5s"), Ok(Duration::from_millis(1500)));
        assert_eq!(duration("200us"), Ok(Duration::from_micros(200)));
        assert_eq!(duration("2m"), Ok(Duration::from_secs(120)));
        assert_eq!(duration("80"), Ok(Duration::from_millis(80)));
        assert!(duration("fast").is_err());
        assert!(duration("5h").is_err());
    }

    #[test]
    fn sizes_and_bandwidths() {
        assert_eq!(size("256KiB"), Ok(256 * 1024));
        assert_eq!(size("64k"), Ok(64 * 1024));
        assert_eq!(size("1MB"), Ok(1_000_000));
        assert_eq!(size("1500"), Ok(1500));
        assert_eq!(bandwidth("10mbit"), Ok(1_250_000));
        assert_eq!(bandwidth("512kbit/s"), Ok(64_000));
        assert_eq!(bandwidth("2MB"), Ok(2_000_000));
        assert!(bandwidth("0").is_err());
        assert!(size("-1").is_err());
    }

    #[test]
    fn probabilities() {
        assert_eq!(probability("2%"), Ok(0.02));
        assert_eq!(probability("0.5"), Ok(0.5));
        assert!(probability("120%").is_err());
    }
}
