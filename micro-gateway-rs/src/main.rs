use axum::{
    BoxError, Router,
    middleware::{self},
    routing::{any, get},
};
use micro_gateway_rs::{
    GatewayState, auth_process, config, handle_main, shutdown_signal, trace_context_middleware,
};

const LOGO: &str = r#"
    _
   / \   __  ___   _ _ __ ___
  / _ \  \ \/ / | | | '_ ` _ \
 / ___ \  >  <| |_| | | | | | |
/_/   \_\/_/\_\\__,_|_| |_| |_|
"#;

fn main() -> Result<(), BoxError> {
    let config = config::load()?;
    let telemetry = config.otlp().init(
        &config.server.name,
        env!("CARGO_PKG_VERSION"),
        &config.log.level,
        0.05,
    )?;

    let runtime = tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        .build()
        .expect("Failed to create Tokio runtime");

    let result = runtime.block_on(async_main(config));

    telemetry.shutdown();

    println!("Server shutdown completed");
    result
}

async fn async_main(config: config::AppConfig) -> Result<(), BoxError> {
    tracing::info!("{}", LOGO);

    let port = config.server.port;
    let state = GatewayState::from_config(config);
    let app = Router::new()
        .route("/actuator/health", get(|| async { "OK" }))
        .route("/{*wildcard}", any(handle_main))
        .layer(middleware::from_fn_with_state(state.clone(), auth_process))
        .layer(middleware::from_fn_with_state((), trace_context_middleware))
        .with_state(state);

    let listener = tokio::net::TcpListener::bind(("0.0.0.0", port)).await?;
    axum::serve(listener, app)
        .with_graceful_shutdown(shutdown_signal())
        .await?;

    Ok(())
}
