use config::{Config, ConfigError, Environment};
use megalith_otel::OtlpConfig;
use serde::Deserialize;

#[derive(Deserialize)]
pub struct AppConfig {
    pub server: ServerConfig,
    otel: OtelConfig,
    pub log: LogConfig,
    pub(crate) megalith: MegalithConfig,
}

#[derive(Deserialize)]
pub struct ServerConfig {
    pub name: String,
    pub port: u16,
}

#[derive(Deserialize)]
struct OtelConfig {
    exporter: ExporterConfig,
}

#[derive(Deserialize)]
struct ExporterConfig {
    otlp: OtlpConfig,
}

#[derive(Debug, Deserialize)]
pub struct LogConfig {
    pub level: String,
}

#[derive(Debug, Deserialize)]
pub(crate) struct MegalithConfig {
    pub blog: BlogConfig,
}

#[derive(Debug, Deserialize)]
pub(crate) struct BlogConfig {
    pub auth: AuthConfig,
    pub frontend: FrontendConfig,
}

#[derive(Debug, Deserialize)]
pub(crate) struct AuthConfig {
    pub url: String,
    pub timeout_ms: u64,
    pub max_inflight: usize,
}

#[derive(Debug, Deserialize)]
pub(crate) struct FrontendConfig {
    pub allowed_origins: String,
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
