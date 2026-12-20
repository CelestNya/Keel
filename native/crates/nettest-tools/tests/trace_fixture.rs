//! Parses the trace written by `TraceWriterTest.sampleTrace()` on the Java side, so a
//! format change on either side fails a test.

// Test helpers outside #[test] functions; byte patterns intentionally wrap.
#![allow(clippy::unwrap_used, clippy::cast_possible_truncation)]

use nettest_tools::bench::{self, Scheme};
use nettest_tools::trace::{Record, Trace};

fn packet(time_us: u64, sent: bool, type_id: u32, data: Vec<u8>) -> Record {
    Record::Packet {
        time_us,
        sent,
        type_id,
        data,
    }
}

#[test]
fn java_fixture_parses_exactly() {
    let trace = Trace::read(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/tests/fixtures/sample.nttrace"
    ))
    .expect("fixture is readable");
    assert!(!trace.server);
    assert!(!trace.truncated);
    assert_eq!(trace.start_millis, 1_700_000_000_000);
    assert_eq!(
        trace.types,
        ["intention", "keep_alive", "level_chunk_with_light"]
    );
    let chunk: Vec<u8> = (0..300u32).map(|i| (i * 7) as u8).collect();
    assert_eq!(
        trace.records,
        [
            packet(1, true, 0, vec![0x00, 0xF2, 0x05, 0x09, 0x6C]),
            Record::Flush { time_us: 2 },
            packet(300, false, 1, vec![0x26, 1, 2, 3, 4, 5, 6, 7, 8]),
            packet(20_000, false, 2, chunk),
            Record::ReadComplete { time_us: 20_001 },
            packet(3_000_000, true, 0, vec![1, 2, 3]),
            Record::Flush { time_us: 3_000_001 },
        ]
    );

    let summary = bench::summarize(&trace);
    assert_eq!(summary[0].name, "level_chunk_with_light");
    assert_eq!(summary[0].received_bytes, 300);
    let results = bench::compare(&trace, true, &[Scheme::Raw]).unwrap();
    assert_eq!(results[0].batches, 2);
    assert_eq!(results[0].output_bytes, 1 + 5 + 1 + 3);
}
