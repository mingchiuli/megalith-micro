"""Select build matrices and deployment order from a GitHub event."""

from __future__ import annotations

import json
import os
import subprocess
from collections.abc import Iterable
from collections.abc import Set as AbstractSet
from functools import lru_cache
from pathlib import Path
from typing import cast

from .common import entrypoint, run, write_outputs

JAVA_MODULES = {"micro-base": "micro-base-java"}
JAVA_SERVICES = tuple(JAVA_MODULES)
RUST_MODULES = {
    "micro-auth": "micro-auth-rs",
    "micro-exhibit": "micro-exhibit-rs",
    "micro-search": "micro-search-rs",
    "micro-sync-rs": "micro-sync-rs",
    "micro-gateway-rs": "micro-gateway-rs",
}
RUST_SERVICES = tuple(RUST_MODULES)
BACKEND_MODULES = JAVA_MODULES | RUST_MODULES
FRONTEND = "megalith-frontend"
SERVICE_ORDER = (*JAVA_SERVICES, *RUST_SERVICES, FRONTEND)
JAVA_CHECK_ONLY_LIBS = ("libs/java/cache-java/", "libs/java/common-arch-java/")
RUST_DIRECTORIES = ("libs/rust/", *(directory + "/" for directory in RUST_MODULES.values()))
RUST_FILES = {"Cargo.toml", "Cargo.lock", ".dockerignore"}
FRONTEND_FILES = {"package.json", "bun.lock"}
WORKFLOW = ".github/workflows/main-services.yml"
JAVA_FILES = {
    "build.gradle.kts",
    "settings.gradle.kts",
    "gradlew",
    "gradlew.bat",
    "gradle.properties",
}


def requested_services(value: str) -> set[str]:
    selected: set[str] = set()
    for service in (value or "all").split():
        if service == "all":
            selected.update(SERVICE_ORDER)
        elif service in SERVICE_ORDER:
            selected.add(service)
        else:
            raise ValueError(f"Unknown service '{service}'")
    return selected


@lru_cache(maxsize=1)
def rust_library_consumers() -> dict[str, set[str]]:
    result = run("cargo", "metadata", "--format-version", "1", "--no-deps", "--offline", "--locked",
                 capture_output=True)
    metadata = json.loads(result.stdout)
    root = Path(metadata["workspace_root"])
    dependencies = {
        Path(package["manifest_path"]).parent: {
            Path(dep["path"]) for dep in package["dependencies"]
            if dep.get("path") and dep["kind"] != "dev"
        }
        for package in metadata["packages"]
    }
    consumers: dict[str, set[str]] = {
        path.relative_to(root).as_posix(): set() for path in dependencies
        if path.is_relative_to(root / "libs/rust")
    }
    for service, directory in RUST_MODULES.items():
        pending = [root / directory]
        visited: set[Path] = set()
        while pending:
            path = pending.pop()
            if path in visited:
                continue
            visited.add(path)
            pending.extend(dependencies[path])
            relative = path.relative_to(root).as_posix()
            if relative in consumers:
                consumers[relative].add(service)
    return consumers


def is_base_input(path: str) -> bool:
    return not path.startswith(JAVA_CHECK_ONLY_LIBS) and (
        path.startswith(("micro-base-java/", "libs/java/", "gradle/")) or path in JAVA_FILES
    )


def is_test_input(path: str) -> bool:
    if path.startswith("micro-frontend-ts/"):
        return (path.startswith(("micro-frontend-ts/e2e/", "micro-frontend-ts/e2e-live/",
                                 "micro-frontend-ts/src/test/", "micro-frontend-ts/playwright."))
                or "/__tests__/" in path or path.endswith((".test.ts", ".spec.ts", "/tsconfig.vitest.json")))
    if path.startswith(("micro-base-java/", "libs/java/")):
        return "/src/test/" in path or "/src/integrationTest/" in path
    if path.startswith(RUST_DIRECTORIES):
        # Cargo integration tests and benches live beside src, including those of nested crates.
        for directory in Path(path).parts[:-1]:
            if directory == "src":
                return False
            if directory in {"tests", "benches"}:
                return True
    return False


def services_for_paths(paths: Iterable[str]) -> set[str]:
    selected: set[str] = set()
    for path in paths:
        if path.endswith(".md") or is_test_input(path):
            continue
        if is_base_input(path):
            selected.update(JAVA_SERVICES)
        elif path.startswith("libs/rust/"):
            consumers = rust_library_consumers()
            owner = next((p.as_posix() for p in Path(path).parents if p.as_posix() in consumers), None)
            # A removed or relocated crate may no longer be in the checked-out manifest.
            selected.update(RUST_SERVICES if owner is None else consumers[owner])
        elif path in RUST_FILES:
            selected.update(RUST_SERVICES)
        elif path.startswith("micro-frontend-ts/") or path in FRONTEND_FILES:
            selected.add(FRONTEND)
        else:
            selected.update(service for service, directory in BACKEND_MODULES.items()
                            if path.startswith(f"{directory}/"))
    return selected


def needs_cache_interop(paths: Iterable[str]) -> bool:
    return any(
        not path.endswith(".md") and (
            path.startswith(("libs/java/cache-java/", "libs/rust/cache-rs/", "libs/java/common-native-hints-java/", "gradle/", "scripts/"))
            or path in JAVA_FILES | {"Cargo.toml", "Cargo.lock", WORKFLOW}
        )
        for path in paths
    )


def changed_paths(before: str | None, after: str) -> list[str] | None:
    if before and before != "0" * 40:
        try:
            _ = run(
                "git",
                "cat-file",
                "-e",
                f"{before}^{{commit}}",
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            )
        except subprocess.CalledProcessError:
            print("::warning::Previous commit is unavailable; building all services.")
            return None
        result = run(
            "git",
            "diff",
            "--no-renames",
            "--name-only",
            "-z",
            before,
            after,
            capture_output=True,
        )
    elif before == "0" * 40:
        result = run(
            "git", "ls-tree", "-r", "--name-only", "-z", after, capture_output=True
        )
    else:
        print("::warning::Push has no previous commit; building all services.")
        return None
    return result.stdout.split("\0")


def service_outputs(selected: AbstractSet[str]) -> dict[str, str]:
    java = [service for service in JAVA_SERVICES if service in selected]
    rust = [
        {"service": service, "directory": directory}
        for service, directory in RUST_MODULES.items()
        if service in selected
    ]
    ordered = [service for service in SERVICE_ORDER if service in selected]
    return {
        "java-services": json.dumps(java, separators=(",", ":")),
        "rust-services": json.dumps(rust, separators=(",", ":")),
        "deploy-services": " ".join(ordered),
        "has-java": str(bool(java)).lower(),
        "has-rust": str(bool(rust)).lower(),
        "has-frontend": str(FRONTEND in selected).lower(),
        "has-services": str(bool(ordered)).lower(),
    }


def outputs_for_paths(paths: list[str] | None) -> dict[str, str]:
    if paths is None:
        return manual_outputs(set(SERVICE_ORDER))
    paths = [p for p in paths if p and not p.endswith(".md")]
    outputs = service_outputs(services_for_paths(paths))
    tooling = any(p == WORKFLOW or p.startswith("scripts/") for p in paths)
    java = any(p.startswith(("micro-base-java/", "libs/java/", "gradle/", "docs/sql/base/"))
               or p in JAVA_FILES for p in paths)
    rust = any(p.startswith(RUST_DIRECTORIES) or p in RUST_FILES for p in paths)
    frontend = any(p.startswith("micro-frontend-ts/") or p in FRONTEND_FILES for p in paths)
    base_contract = any(
        is_base_input(p) or p.startswith(("libs/rust/api-rs/", "libs/rust/otel-rs/", "docs/sql/base/"))
        or p in {"Cargo.toml", "Cargo.lock"} for p in paths
    )
    outputs.update({
        "check-java": str(tooling or java).lower(),
        "check-rust": str(tooling or rust).lower(),
        "check-frontend": str(tooling or frontend).lower(),
        "cache-interop": str(needs_cache_interop(paths)).lower(),
        "base-contract": str(tooling or base_contract).lower(),
    })
    return outputs


def manual_outputs(selected: AbstractSet[str]) -> dict[str, str]:
    outputs = service_outputs(selected)
    for language in ("java", "rust", "frontend"):
        outputs[f"check-{language}"] = outputs[f"has-{language}"]
    outputs["cache-interop"] = str(bool(selected & {"micro-base", "micro-auth", "micro-exhibit"})).lower()
    outputs["base-contract"] = str(bool(selected & {"micro-base", "micro-auth", "micro-exhibit", "micro-search", "micro-gateway-rs"})).lower()
    return outputs


def pull_request_paths(event: dict[str, object]) -> list[str] | None:
    request = cast(dict[str, object], event["pull_request"])
    base = cast(dict[str, str], request["base"])["sha"]
    head = cast(dict[str, str], request["head"])["sha"]
    try:
        for sha in (base, head):
            _ = run(
                "git", "cat-file", "-e", f"{sha}^{{commit}}",
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            )
        ancestor = run("git", "merge-base", base, head, capture_output=True).stdout.strip()
    except subprocess.CalledProcessError:
        print("::warning::PR commits are unavailable; checking all services.")
        return None
    return changed_paths(ancestor, head)


def main() -> None:
    event = cast(
        dict[str, object],
        json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text(encoding="utf-8")),
    )
    if os.environ["GITHUB_EVENT_NAME"] == "workflow_dispatch":
        selected = requested_services(os.environ.get("SERVICES_INPUT", "all"))
        outputs = manual_outputs(selected)
    else:
        if os.environ["GITHUB_EVENT_NAME"] == "pull_request":
            paths = pull_request_paths(event)
        else:
            before = event.get("before")
            if before is not None and not isinstance(before, str):
                raise ValueError("Push event contains an invalid previous commit")
            paths = changed_paths(before, os.environ["GITHUB_SHA"])
        outputs = outputs_for_paths(paths)
    write_outputs(outputs)
    print(f"Selected services: {outputs['deploy-services'] or 'none'}")


if __name__ == "__main__":
    entrypoint(main)
