import json
import re
import subprocess
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

from scripts import deploy, services


class ServiceSelectionTest(unittest.TestCase):
    @patch.object(services, "run")
    def test_pr_uses_merge_base_and_head(self, run: Mock) -> None:
        run.side_effect = [None, None, subprocess.CompletedProcess([], 0, "ancestor\n"),
                           None, subprocess.CompletedProcess([], 0, "micro-frontend-ts/src/App.vue\0")]
        result = services.pull_request_paths({"pull_request": {
            "base": {"sha": "base"}, "head": {"sha": "head"}}})
        assert result is not None, "Expected changed paths when the PR commits are available"
        self.assertIn("micro-frontend-ts/src/App.vue", result)
        self.assertEqual(("git", "merge-base", "base", "head"), run.call_args_list[2].args)
        self.assertEqual("ancestor", run.call_args_list[-1].args[-2])
        self.assertEqual("head", run.call_args_list[-1].args[-1])

    @patch.object(services, "run", side_effect=subprocess.CalledProcessError(1, "git"))
    def test_missing_commit_checks_every_service(self, _run: Mock) -> None:
        self.assertIsNone(services.pull_request_paths({"pull_request": {
            "base": {"sha": "base"}, "head": {"sha": "head"}}}))
        self.assertIsNone(services.changed_paths("missing", "head"))

    def test_database_detail_provider_and_consumer_deploy_before_old_search_route_is_removed(self) -> None:
        selected = {"micro-base", "micro-exhibit-rs", "micro-search-rs"}
        self.assertEqual("micro-base micro-exhibit-rs micro-search-rs", services.service_outputs(selected)["deploy-services"])

    def test_shared_java_change_checks_java_and_docs_do_not_deploy(self) -> None:
        self.assertEqual(set(), services.services_for_paths(["libs/java/cache-java/src/main/Foo.java"]))
        self.assertEqual(set(), services.services_for_paths(["README.md"]))
        self.assertEqual(set(services.JAVA_SERVICES), services.services_for_paths([
            "libs/java/common-native-hints-java/src/main/java/wiki/chiu/micro/common/nativehints/config/NettyRuntimeHints.java"
        ]))

    def test_cache_interop_inputs_are_independent_of_deployment(self) -> None:
        for path in ["libs/java/cache-java/src/Reader.java", "libs/rust/cache-rs/macros-rs/src/lib.rs", "Cargo.lock"]:
            self.assertTrue(services.needs_cache_interop([path]))
        self.assertEqual("false", services.outputs_for_paths(["micro-frontend-ts/src/App.vue", "libs/java/cache-java/README.md"])["cache-interop"])
        macro = services.outputs_for_paths(["libs/rust/cache-rs/macros-rs/src/lib.rs"])
        self.assertEqual(("true", "false"), (macro["cache-interop"], macro["has-java"]))
        self.assertEqual("true", services.outputs_for_paths(None)["cache-interop"])

    def test_shared_rust_telemetry_builds_every_rust_service(self) -> None:
        self.assertEqual(set(services.RUST_SERVICES), services.services_for_paths(["libs/rust/otel-rs/src/lib.rs"]))

    def test_workspace_checks_do_not_publish_unrelated_images(self) -> None:
        for path in ["libs/java/cache-java/src/main/Foo.java", "libs/java/common-arch-java/build.gradle.kts",
                     "micro-base-java/src/integrationTest/java/Fixture.java"]:
            outputs = services.outputs_for_paths([path])
            self.assertEqual(("true", "false"), (outputs["check-java"], outputs["has-services"]))
        for path in ["libs/rust/cache-rs/src/cache.rs", "libs/rust/cache-rs/macros-rs/src/lib.rs"]:
            self.assertEqual({"micro-auth-rs", "micro-exhibit-rs"}, services.services_for_paths([path]))
        outputs = services.outputs_for_paths(["libs/rust/api-rs/tests/base_contract.rs"])
        self.assertEqual(("true", "true", "false"), (outputs["check-rust"], outputs["base-contract"], outputs["has-services"]))
        self.assertEqual(set(services.RUST_SERVICES) - {"micro-sync-rs"},
                         services.services_for_paths(["libs/rust/api-rs/src/user.rs"]))
        tools = services.outputs_for_paths(["scripts/checks.py"])
        self.assertEqual("false", tools["has-services"])
        self.assertTrue(all(tools[key] == "true" for key in ["check-java", "check-rust", "check-frontend", "base-contract", "cache-interop"]))
        self.assertEqual(set(services.RUST_SERVICES), services.services_for_paths(["libs/rust/removed/src/lib.rs"]))

    def test_module_suffixes_preserve_deployment_service_names(self) -> None:
        paths = ["micro-base-java/src/main/Main.java", "micro-frontend-ts/src/App.vue"]
        outputs = services.outputs_for_paths(paths)
        self.assertEqual("micro-base megalith-frontend", outputs["deploy-services"])
        self.assertEqual(["micro-base"], json.loads(outputs["java-services"]))

    def test_deployment_contract_change_builds_all_services_in_order(self) -> None:
        outputs = services.outputs_for_paths(["scripts/deploy.py"])
        self.assertEqual(list(deploy.SERVICE_ORDER), outputs["deploy-services"].split())
        self.assertEqual("micro-base", outputs["deploy-services"].split()[0])
        self.assertEqual("true", outputs["cache-interop"])

    def test_search_module_and_manual_dispatch_use_the_same_name(self) -> None:
        selected = services.services_for_paths(["micro-search-rs/src/lib.rs"])
        self.assertEqual({"micro-search-rs"}, selected)
        self.assertEqual(selected, services.requested_services("micro-search-rs"))
        with self.assertRaises(ValueError):
            services.requested_services("micro-search")
        outputs = services.service_outputs(selected)
        self.assertEqual("micro-search-rs", outputs["deploy-services"])
        self.assertEqual(["micro-search-rs"], json.loads(outputs["rust-services"]))

    def test_rust_service_image_and_entrypoint_match(self) -> None:
        workflow = Path(".github/workflows/main-services.yml").read_text()
        self.assertIn("tags: mingchiuli/megalith-${{ matrix.service }}:latest", workflow)
        self.assertIn("file: ${{ matrix.service }}/Dockerfile", workflow)
        matrix = services.service_outputs(services.SERVICE_ORDER)["rust-services"]
        for service in json.loads(matrix):
            with self.subTest(service=service):
                self.assertTrue(service.endswith("-rs"))
                image, override = deploy.compose_override(service, "test")
                self.assertEqual(f"mingchiuli/megalith-{service}:latest", image)
                self.assertEqual(image, override["services"][service]["image"])
                dockerfile = Path(service, "Dockerfile").read_text()
                self.assertIn(f'CMD ["/app/{service}"]', dockerfile)

    def test_optional_checks_cannot_silently_skip_selected_builds(self) -> None:
        workflow = Path(".github/workflows/main-services.yml").read_text()
        for language, path in (("java", "micro-base-java/src/main/Main.java"),
                               ("rust", "micro-search-rs/src/lib.rs"),
                               ("frontend", "bun.lock")):
            with self.subTest(language=language):
                outputs = services.outputs_for_paths([path])
                self.assertEqual("true", outputs[f"has-{language}"])
                self.assertEqual("false", outputs["cache-interop"])
                job = workflow.split(f"\n  build-{language}:", 1)[1].split("    steps:", 1)[0]
                self.assertIn("!cancelled()", job)
                self.assertIn("needs.quality-gate.result == 'success'", job)
                self.assertIn(f"needs.changes.outputs.has-{language} == 'true'", job)

    def test_pr_cannot_enter_any_publish_or_deploy_job(self) -> None:
        workflow = Path(".github/workflows/main-services.yml").read_text()
        for name in ("build-java", "build-rust", "build-frontend", "deploy"):
            job = re.split(r"\n  (?=\S)", workflow.split(f"\n  {name}:", 1)[1])[0]
            # The guard precedes each job's first step, including the multiline deploy condition.
            self.assertIn("github.event_name != 'pull_request'", job.split("    steps:", 1)[0])

    def test_missing_selected_build_fails_before_deployment(self) -> None:
        workflow = Path(".github/workflows/main-services.yml").read_text()
        guard, steps = workflow.split("\n  deploy:", 1)[1].split("    steps:", 1)
        self.assertIn("!cancelled()", guard)
        self.assertIn("needs.quality-gate.result == 'success'", guard)
        self.assertIn("needs.changes.outputs.has-services == 'true'", guard)
        self.assertNotIn("needs.build-", guard)
        check = steps.split("      - name: Checkout", 1)[0]
        for language in ("java", "rust", "frontend"):
            self.assertIn(f"needs.changes.outputs.has-{language} != 'true' || "
                          f"needs.build-{language}.result == 'success'", check)
        self.assertIn('test "$BUILT" = true', check)


if __name__ == "__main__":
    _ = unittest.main()
