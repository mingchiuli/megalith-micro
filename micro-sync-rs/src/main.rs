use micro_sync_rs::{config, set_route, shutdown_signal, trace_context_middleware};
use std::net::SocketAddr;
use std::time::Duration;
use tokio::net::TcpListener;

const LOGO: &str = r#"
    _
   / \   __  ___   _ _ __ ___
  / _ \  \ \/ / | | | '_ ` _ \
 / ___ \  >  <| |_| | | | | | |
/_/   \_\/_/\_\\__,_|_| |_| |_|
"#;

fn main() {
    let config = config::load().unwrap_or_else(|err| {
        eprintln!("Failed to load config: {:?}", err);
        std::process::exit(1);
    });
    let telemetry = config
        .otlp()
        .init(
            &config.server.name,
            env!("CARGO_PKG_VERSION"),
            &config.log.level,
            0.05,
        )
        .expect("initialize OpenTelemetry");

    let runtime = tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        .build()
        .expect("Failed to create Tokio runtime");

    let result = runtime.block_on(async {
        tracing::info!("{}", LOGO);

        let addr = SocketAddr::from(([0, 0, 0, 0], config.server.port));

        let listener = TcpListener::bind(addr)
            .await
            .expect("Failed to bind to address");
        tracing::info!("Server listening on {}", addr);

        let (router, mut tasks) = set_route(config)
            .await
            .expect("Failed to initialize Redis session store");
        let app = router.layer(axum::middleware::from_fn(trace_context_middleware));
        let server = axum::serve(listener, app).with_graceful_shutdown(shutdown_signal());
        let result = tokio::select! {
            result = server.into_future() => result,
            exit = tasks.join_next() => Err(std::io::Error::other(
                format!("collaboration worker exited unexpectedly: {exit:?}"),
            )),
        };
        if tokio::time::timeout(Duration::from_secs(5), tasks.shutdown())
            .await
            .is_err()
        {
            tracing::warn!("collaboration workers exceeded shutdown deadline");
        }
        result
    });

    telemetry.shutdown();
    result.expect("Server error");

    println!("Server shutdown completed");
}
