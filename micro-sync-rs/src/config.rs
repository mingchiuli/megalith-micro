use config::{Config, ConfigError, Environment};
use megalith_otel::OtlpConfig;
use serde::Deserialize;

#[derive(Deserialize)]
pub struct AppConfig {
    pub server: ServerConfig,
    pub(crate) redis: RedisConfig,
    pub(crate) sync: SyncConfig,
    pub(crate) worker: WorkerConfig,
    otel: OtelConfig,
    pub log: LogConfig,
}

#[derive(Deserialize)]
pub struct ServerConfig {
    pub name: String,
    pub port: u16,
}

#[derive(Clone, Deserialize)]
pub struct RedisConfig {
    pub url: String,
    pub prefix: String,
}

#[derive(Clone, Deserialize)]
pub struct SyncConfig {
    pub session_retention_seconds: u64,
    pub lease_heartbeat_seconds: u64,
    pub lease_timeout_seconds: u64,
    pub stream_safety_seconds: u64,
    pub relay_block_millis: usize,
    pub relay_batch_size: usize,
    pub connection_buffer: usize,
    pub initial_sync_timeout_seconds: u64,
}

#[derive(Clone, Deserialize)]
pub struct WorkerConfig {
    pub task_debounce_seconds: u64,
    pub task_timeout_seconds: u64,
    pub concurrency: usize,
}

#[derive(Deserialize)]
struct OtelConfig {
    exporter: ExporterConfig,
}

#[derive(Deserialize)]
struct ExporterConfig {
    otlp: OtlpConfig,
}

#[derive(Deserialize)]
pub struct LogConfig {
    pub level: String,
}

impl AppConfig {
    pub fn otlp(&self) -> &OtlpConfig {
        &self.otel.exporter.otlp
    }
}

/// 环境变量覆盖编译时嵌入的 application.yml。
pub fn load() -> Result<AppConfig, ConfigError> {
    const DEFAULT_CONFIG: &str = include_str!("../application.yml");

    Config::builder()
        .add_source(config::File::from_str(
            DEFAULT_CONFIG,
            config::FileFormat::Yaml,
        ))
        .add_source(Environment::default().separator("_").try_parsing(true))
        .add_source(Environment::default().separator("__").try_parsing(true))
        .build()?
        .try_deserialize()
}
