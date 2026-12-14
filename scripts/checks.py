"""Named quality and image-build commands used by the service workflow."""

import json
import os
import xml.etree.ElementTree as ET

from .common import ROOT, entrypoint, parse_command, run
from .services import JAVA_MODULES

COMMANDS = {
    "java": (("./gradlew", "check"),),
    "java-integration": (
        (
            "./gradlew",
            ":micro-base-java:integrationTest",
            ":cache-java:integrationTest",
        ),
    ),
    "base-native-smoke": (
        (
            "./gradlew",
            ":micro-base-java:integrationTest",
            "--tests",
            "*BlogApplicationStartupIntegrationTest",
        ),
    ),
    "scripts": (("python3", "-m", "unittest", "discover", "-s", "scripts/tests"),),
    "rust-fmt": (("cargo", "fmt", "--all", "--", "--check"),),
    "rust-clippy": (
        ("cargo", "clippy", "--workspace", "--all-targets", "--", "-D", "warnings"),
    ),
    "rust-test": (("cargo", "test", "--workspace"),),
    "search-integration": (
        ("cargo", "test", "-p", "micro-search-rs", "--lib", "--test", "service", "--", "--ignored"),
    ),
    "rust-redis": (
        (
            "cargo",
            "test",
            "-p",
            "micro-sync-rs",
            "redis_store_round_trip_when_configured",
            "--",
            "--ignored",
        ),
    ),
    "frontend-install": (("bun", "install", "--frozen-lockfile"),),
    "frontend-lint": (("bun", "run", "--filter", "megalith-frontend-ts", "lint"),),
    "frontend-quality": (
        ("bun", "run", "frontend:check"),
    ),
    "frontend-build": (
        ("bun", "run", "frontend:build"),
        ("bun", "run", "frontend:test:ssr"),
        ("bun", "run", "frontend:test:otel"),
    ),
    "java-info": (("java", "--version"), ("native-image", "--version")),
}


def base_contract() -> None:
    result = run("cargo", "test", "--locked", "-p", "megalith-api-rs", "--features", "client",
                 "--test", "base_contract", "--no-run", "--message-format=json", capture_output=True)
    artifacts = (json.loads(line) for line in result.stdout.splitlines())
    probe, = (a["executable"] for a in artifacts if a.get("executable") and a["target"]["name"] == "base_contract")
    os.environ["MICRO_BASE_CONTRACT_PROBE"] = probe
    suite = "wiki.chiu.micro.blog.BlogApplicationStartupIntegrationTest"
    run("./gradlew", ":micro-base-java:integrationTest", "--tests", f"{suite}.servesTheRustBaseClientContract")
    report = ROOT / f"micro-base-java/build/test-results/integrationTest/TEST-{suite}.xml"
    case = ET.parse(report).getroot().find("testcase[@name='servesTheRustBaseClientContract()']")
    if case is None or case.find("skipped") is not None:
        raise RuntimeError("Base contract fixture did not run; Docker must be available")


def main() -> None:
    command = parse_command(__doc__, [*COMMANDS, "base-contract", "java-aot", "java-image"])
    if command == "base-contract":
        base_contract()
        return
    if command == "base-native-smoke" and not os.environ.get("MICRO_BASE_NATIVE_EXECUTABLE"):
        raise ValueError("MICRO_BASE_NATIVE_EXECUTABLE is required for the native image smoke test")
    if command in {"java-aot", "java-image"}:
        service = os.environ["SERVICE"]
        if service not in JAVA_MODULES:
            raise ValueError(f"Unknown Java service '{service}'")
        task = "processAot" if command == "java-aot" else "bootBuildImage"
        _ = run("./gradlew", f":{JAVA_MODULES[service]}:{task}")
        return
    if command == "java-info":
        for variable in ("GRAALVM_HOME", "JAVA_HOME"):
            print(f"{variable}: {os.environ.get(variable, '')}", flush=True)
    for args in COMMANDS[command]:
        _ = run(*args)


if __name__ == "__main__":
    entrypoint(main)
