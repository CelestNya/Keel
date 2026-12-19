//! Forwards Rust `log` records to the Java logging facade.

use jni::objects::JValue;
use jni::signature::{Primitive, ReturnType};
use log::{LevelFilter, Log, Metadata, Record};

use crate::jvm;

/// Mirrors the level constants of `dev.nettest.core.nativeio.NativeBridge`.
fn level_filter(level: i32) -> LevelFilter {
    match level {
        i32::MIN..=0 => LevelFilter::Off,
        1 => LevelFilter::Error,
        2 => LevelFilter::Warn,
        3 => LevelFilter::Info,
        4 => LevelFilter::Debug,
        _ => LevelFilter::Trace,
    }
}

fn level_code(level: log::Level) -> i32 {
    match level {
        log::Level::Error => 1,
        log::Level::Warn => 2,
        log::Level::Info => 3,
        log::Level::Debug => 4,
        log::Level::Trace => 5,
    }
}

struct JavaLogger;

impl Log for JavaLogger {
    fn enabled(&self, metadata: &Metadata<'_>) -> bool {
        metadata.level() <= log::max_level()
    }

    fn log(&self, record: &Record<'_>) {
        if !self.enabled(record.metadata()) {
            return;
        }
        let Some(jvm) = jvm::get() else { return };
        jvm.with_env(|env| {
            let target = env.new_string(record.target())?;
            let message = env.new_string(record.args().to_string())?;
            // SAFETY: the method ID was resolved against `bridge` with this exact signature.
            unsafe {
                env.call_static_method_unchecked(
                    jvm.bridge_class(),
                    jvm.log,
                    ReturnType::Primitive(Primitive::Void),
                    &[
                        JValue::Int(level_code(record.level())).as_jni(),
                        JValue::Object(&target).as_jni(),
                        JValue::Object(&message).as_jni(),
                    ],
                )?;
            }
            Ok(())
        });
    }

    fn flush(&self) {}
}

/// Installs the forwarding logger. Only the level changes on repeated calls.
pub(crate) fn install(level: i32) {
    let _ = log::set_logger(&JavaLogger);
    log::set_max_level(level_filter(level));
}
