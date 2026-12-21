//! Weak-network proxy for manual tests with real Minecraft clients and servers.

use std::net::SocketAddr;
use std::process::ExitCode;
use std::time::Duration;

use keel_tools::netsim::{DirectionStats, LinkConfig, Netsim, NetsimConfig};
use keel_tools::parse;

const USAGE: &str = "\
Usage: keel-netsim --upstream HOST:PORT [options]

Forwards UDP (QUIC) and TCP on one port to the upstream server, degrading the link.

Options:
  --listen ADDR:PORT     address to listen on (default 0.0.0.0:25566)
  --delay DURATION       one-way delay, e.g. 50ms (RTT is the sum of both directions)
  --jitter DURATION      extra uniformly distributed delay, e.g. 10ms
  --loss PROBABILITY     UDP packet loss, e.g. 2% or 0.02
  --bandwidth RATE       bottleneck rate, e.g. 10mbit, 512kbit, 1MB
  --shared-downlink      share one UDP server-to-client queue and bandwidth across all players
  --queue SIZE           bottleneck queue before UDP tail drop (default 256KiB)
  --blackout DURATION    length of periodic outages (requires --blackout-every)
  --blackout-every DURATION  interval between outage starts
  --seed N               random seed (default 24301)
  --stats-every DURATION interval of the statistics line (default 5s, 0 disables periodic output)
  --no-udp, --no-tcp     proxy only one protocol

Link options apply to both directions. Prefix them with up- (client to server) or
down- (server to client) to set one direction, e.g. --down-bandwidth 20mbit.
";

struct Options {
    config: NetsimConfig,
    blackout: Option<(Duration, Duration)>,
    stats_every: Duration,
}

fn parse_args(args: &[String]) -> Result<Options, String> {
    let mut listen: SocketAddr = "0.0.0.0:25566".parse().map_err(|_| "bad default")?;
    let mut upstream = None;
    let mut up = LinkConfig::default();
    let mut down = LinkConfig::default();
    let mut shared_downlink = false;
    let mut seed = 0x5EED;
    let (mut udp, mut tcp) = (true, true);
    let (mut blackout, mut blackout_every) = (None, None);
    let mut stats_every = Duration::from_secs(5);

    let mut iter = args.iter();
    while let Some(arg) = iter.next() {
        let name = arg
            .strip_prefix("--")
            .ok_or_else(|| format!("unexpected argument {arg}"))?;
        match name {
            "shared-downlink" => {
                shared_downlink = true;
                continue;
            }
            "no-udp" => {
                udp = false;
                continue;
            }
            "no-tcp" => {
                tcp = false;
                continue;
            }
            "help" => return Err(String::new()),
            _ => {}
        }
        let value = iter
            .next()
            .ok_or_else(|| format!("--{name} needs a value"))?;
        let (key, links): (&str, Vec<&mut LinkConfig>) = if let Some(key) = name.strip_prefix("up-")
        {
            (key, vec![&mut up])
        } else if let Some(key) = name.strip_prefix("down-") {
            (key, vec![&mut down])
        } else {
            (name, vec![&mut up, &mut down])
        };
        match key {
            "delay" => set(links, parse::duration(value)?, |l, v| l.delay = v),
            "jitter" => set(links, parse::duration(value)?, |l, v| l.jitter = v),
            "loss" => set(links, parse::probability(value)?, |l, v| l.loss = v),
            "bandwidth" => set(links, parse::bandwidth(value)?, |l, v| {
                l.bandwidth = Some(v)
            }),
            "queue" => set(links, parse::size(value)?, |l, v| l.queue = v),
            _ if name != key => return Err(format!("--{name} is not a link option")),
            "listen" => {
                listen = value
                    .parse()
                    .map_err(|_| format!("invalid address {value}"))?
            }
            "upstream" => upstream = Some(value.clone()),
            "seed" => seed = value.parse().map_err(|_| format!("invalid seed {value}"))?,
            "blackout" => blackout = Some(parse::duration(value)?),
            "blackout-every" => blackout_every = Some(parse::duration(value)?),
            "stats-every" => stats_every = parse::duration(value)?,
            _ => return Err(format!("unknown option --{name}")),
        }
    }
    let upstream = upstream.ok_or("--upstream is required")?;
    let upstream = std::net::ToSocketAddrs::to_socket_addrs(&upstream)
        .map_err(|e| format!("cannot resolve {upstream}: {e}"))?
        .next()
        .ok_or_else(|| format!("cannot resolve {upstream}"))?;
    let blackout = match (blackout, blackout_every) {
        (Some(length), Some(every)) if length < every => Some((length, every)),
        (None, None) => None,
        _ => return Err("--blackout needs a longer --blackout-every".into()),
    };
    let mut config = NetsimConfig::new(listen, upstream);
    config.up = up;
    config.down = down;
    config.shared_downlink = shared_downlink;
    config.seed = seed;
    config.udp = udp;
    config.tcp = tcp;
    Ok(Options {
        config,
        blackout,
        stats_every,
    })
}

fn set<T: Copy>(links: Vec<&mut LinkConfig>, value: T, apply: impl Fn(&mut LinkConfig, T)) {
    links.into_iter().for_each(|link| apply(link, value));
}

fn describe(link: &LinkConfig) -> String {
    let bandwidth = link.bandwidth.map_or_else(
        || "unlimited".to_owned(),
        |rate| format!("{} kbit/s", rate * 8 / 1000),
    );
    format!(
        "delay {:?} jitter {:?} loss {:.2}% bandwidth {bandwidth}",
        link.delay,
        link.jitter,
        link.loss * 100.0
    )
}

fn line(stats: DirectionStats) -> String {
    format!(
        "{} pkts {} KiB, lost {}, queue drops {}, blackout drops {}, UDP input {} B",
        stats.forwarded,
        stats.forwarded_bytes / 1024,
        stats.lost,
        stats.queue_dropped,
        stats.blackout_dropped,
        stats.udp_input_bytes
    )
}

#[tokio::main]
async fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let options = match parse_args(&args) {
        Ok(options) => options,
        Err(error) => {
            if !error.is_empty() {
                eprintln!("error: {error}\n");
            }
            eprint!("{USAGE}");
            return ExitCode::from(2);
        }
    };
    let netsim = match Netsim::start(options.config.clone()).await {
        Ok(netsim) => netsim,
        Err(error) => {
            eprintln!("error: cannot listen on {}: {error}", options.config.listen);
            return ExitCode::FAILURE;
        }
    };
    println!(
        "keel-netsim: {} -> {}",
        netsim.local_addr(),
        options.config.upstream
    );
    println!("  up:   {}", describe(&options.config.up));
    println!("  down: {}", describe(&options.config.down));

    if let Some((length, every)) = options.blackout {
        let shared = std::sync::Arc::new(netsim);
        let blackouts = shared.clone();
        tokio::spawn(async move {
            loop {
                tokio::time::sleep(every - length).await;
                println!("blackout for {length:?}");
                blackouts.set_blackout(true);
                tokio::time::sleep(length).await;
                blackouts.set_blackout(false);
            }
        });
        run(&shared, options.stats_every).await;
    } else {
        run(&netsim, options.stats_every).await;
    }
    ExitCode::SUCCESS
}

async fn run(netsim: &Netsim, stats_every: Duration) {
    let stats = async {
        if stats_every.is_zero() {
            std::future::pending::<()>().await;
        }
        loop {
            tokio::time::sleep(stats_every).await;
            let (up, down) = netsim.stats();
            println!("up   {}\ndown {}", line(up), line(down));
        }
    };
    tokio::select! {
        _ = tokio::signal::ctrl_c() => {}
        () = stats => {}
    }
    let (up, down) = netsim.stats();
    println!("final up   {}\nfinal down {}", line(up), line(down));
}
