//! Summarizes packet traces and compares encodings on them.

use std::path::PathBuf;
use std::process::ExitCode;

use keel_tools::bench::{self, BenchResult, Scheme, VANILLA_THRESHOLD};
use keel_tools::trace::Trace;

const USAGE: &str = "\
Usage: keel-trace summary FILE...
       keel-trace bench FILE... [--threshold N] [--levels 1,3,6] [--window-log 22]

Reads traces recorded with `trace.enabled=true` or `/keel trace start`.

summary  packet counts and uncompressed bytes per type
bench    encoded size of each direction with vanilla zlib, Keel zstd streams and
         reference encodings; zstd results are verified by decoding
";

const TOP_TYPES: usize = 20;

struct BenchOptions {
    threshold: usize,
    levels: Vec<i8>,
    window_log: u8,
}

fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    match run(&args) {
        Ok(()) => ExitCode::SUCCESS,
        Err(error) => {
            if !error.is_empty() {
                eprintln!("error: {error}\n");
            }
            eprint!("{USAGE}");
            ExitCode::from(2)
        }
    }
}

fn run(args: &[String]) -> Result<(), String> {
    let (command, rest) = args.split_first().ok_or_else(String::new)?;
    let mut files = Vec::new();
    let mut options = BenchOptions {
        threshold: VANILLA_THRESHOLD,
        levels: vec![1, 3, 6],
        window_log: 22,
    };
    let mut iter = rest.iter();
    while let Some(arg) = iter.next() {
        let mut value = || iter.next().ok_or_else(|| format!("{arg} needs a value"));
        match arg.as_str() {
            "--threshold" => {
                options.threshold = value()?.parse().map_err(|_| "invalid --threshold")?;
            }
            "--levels" => {
                options.levels = value()?
                    .split(',')
                    .map(|level| level.trim().parse::<i8>())
                    .collect::<Result<_, _>>()
                    .map_err(|_| "invalid --levels")?;
            }
            "--window-log" => {
                options.window_log = value()?.parse().map_err(|_| "invalid --window-log")?;
            }
            "--help" => return Err(String::new()),
            flag if flag.starts_with("--") => return Err(format!("unknown option {flag}")),
            file => files.push(PathBuf::from(file)),
        }
    }
    if files.is_empty() {
        return Err("no trace files given".into());
    }
    for file in files {
        let trace = Trace::read(&file).map_err(|e| format!("{}: {e}", file.display()))?;
        println!("== {}", file.display());
        header(&trace);
        match command.as_str() {
            "summary" => summary(&trace),
            "bench" => bench(&trace, &options)?,
            other => return Err(format!("unknown command {other}")),
        }
        println!();
    }
    Ok(())
}

#[allow(clippy::cast_precision_loss)]
fn header(trace: &Trace) {
    let seconds = trace.duration_us() as f64 / 1e6;
    println!(
        "recorded on the {} side, {seconds:.1} s, {} records{}",
        if trace.server { "server" } else { "client" },
        trace.records.len(),
        if trace.truncated { " (truncated)" } else { "" }
    );
}

#[allow(clippy::cast_precision_loss)]
fn summary(trace: &Trace) {
    let stats = bench::summarize(trace);
    let total: u64 = stats.iter().map(|s| s.sent_bytes + s.received_bytes).sum();
    let seconds = (trace.duration_us() as f64 / 1e6).max(1e-3);
    for (sent, label) in [(true, "sent"), (false, "received")] {
        let batches = trace.batches(sent);
        let bytes: usize = batches.iter().flatten().map(|p| p.len()).sum();
        let packets: usize = batches.iter().map(Vec::len).sum();
        println!(
            "{label:>8}: {packets} packets, {} in {} batches ({:.1} packets/batch), {}/s",
            size(bytes as f64),
            batches.len(),
            packets as f64 / batches.len().max(1) as f64,
            size(bytes as f64 / seconds)
        );
    }
    println!(
        "\n{:>7} {:>10} {:>9} {:>10} {:>9}  type",
        "share", "rx bytes", "rx pkts", "tx bytes", "tx pkts"
    );
    for s in stats.iter().take(TOP_TYPES) {
        println!(
            "{:>6.1}% {:>10} {:>9} {:>10} {:>9}  {}",
            100.0 * (s.sent_bytes + s.received_bytes) as f64 / total.max(1) as f64,
            size(s.received_bytes as f64),
            s.received_packets,
            size(s.sent_bytes as f64),
            s.sent_packets,
            s.name
        );
    }
}

fn bench(trace: &Trace, options: &BenchOptions) -> Result<(), String> {
    let mut schemes = vec![
        Scheme::Raw,
        Scheme::Vanilla {
            threshold: options.threshold,
        },
    ];
    for &level in &options.levels {
        schemes.push(Scheme::ZstdStream {
            level,
            window_log: options.window_log,
        });
        schemes.push(Scheme::Keel {
            level,
            window_log: options.window_log,
        });
    }
    if let Some(&level) = options.levels.first() {
        schemes.push(Scheme::VanillaThenZstd {
            threshold: options.threshold,
            level,
            window_log: options.window_log,
        });
        schemes.push(Scheme::ZstdPacket { level });
    }
    for (sent, label) in [(false, "received"), (true, "sent")] {
        let mut direction = schemes.clone();
        for &level in &options.levels {
            let window_log = options.window_log;
            direction.push(if sent == trace.server {
                Scheme::CompactDownlink { level, window_log }
            } else {
                Scheme::CompactUplink { level, window_log }
            });
        }
        let results = bench::compare(trace, sent, &direction).map_err(|e| e.to_string())?;
        if results.first().is_none_or(|r| r.packets == 0) {
            continue;
        }
        println!(
            "\n{label}: {} packets in {} batches",
            results[0].packets, results[0].batches
        );
        let vanilla = results[1].output_bytes;
        println!(
            "  {:<52} {:>10} {:>8} {:>10} {:>10}",
            "encoding", "bytes", "of raw", "vs vanilla", "encode"
        );
        for result in &results {
            print_result(result, results[0].output_bytes, vanilla);
        }
    }
    Ok(())
}

#[allow(clippy::cast_precision_loss)]
fn print_result(result: &BenchResult, raw: u64, vanilla: u64) {
    let seconds = result.encode_time.as_secs_f64();
    let speed = if seconds > 0.0 {
        format!("{}/s", size(result.payload_bytes as f64 / seconds))
    } else {
        "-".into()
    };
    println!(
        "  {:<52} {:>10} {:>7.1}% {:>9.1}% {:>10}",
        result.scheme.to_string(),
        result.output_bytes,
        100.0 * result.output_bytes as f64 / raw.max(1) as f64,
        100.0 * result.output_bytes as f64 / vanilla.max(1) as f64,
        speed
    );
}

fn size(bytes: f64) -> String {
    const UNITS: [&str; 4] = ["KiB", "MiB", "GiB", "TiB"];
    if bytes < 1024.0 {
        return format!("{bytes:.0} B");
    }
    let mut value = bytes;
    let mut unit = 0;
    while value >= 1024.0 * 1024.0 && unit < UNITS.len() - 1 {
        value /= 1024.0;
        unit += 1;
    }
    format!("{:.1} {}", value / 1024.0, UNITS[unit])
}
