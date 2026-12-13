import subprocess
import unittest
from unittest.mock import patch

from scripts import deploy


class DeploymentTest(unittest.TestCase):
    def test_deployment_leaves_service_discovery_to_host_compose(self) -> None:
        for service in deploy.SERVICE_ORDER:
            with self.subTest(service=service):
                _, override = deploy.compose_override(service, "release")
                env = override["services"][service].get("environment", {})
                expected = {"OTEL_SERVICE_VERSION": "release"} if service == "megalith-frontend" else {}
                self.assertEqual(expected, env)

    def test_missing_base_definition_stops_before_image_or_container_changes(self) -> None:
        with patch.object(deploy, "compose_file", return_value="compose.yml"), patch.object(
            deploy, "run", side_effect=subprocess.CalledProcessError(1, "docker")
        ) as run:
            with self.assertRaises(subprocess.CalledProcessError):
                deploy.deploy_service("micro-base", "release")
        run.assert_called_once_with(
            "docker", "compose", "-f", "compose.yml", "config", "--quiet", "micro-base"
        )

    def test_exited_container_reports_logs_immediately(self) -> None:
        compose = ("docker", "compose", "-f", "compose.yml")
        with patch.object(
            deploy, "run", return_value=subprocess.CompletedProcess([], 0, "exited\n")
        ) as run, patch.object(deploy.time, "sleep") as sleep:
            with self.assertRaisesRegex(RuntimeError, "micro-base.*exited"):
                deploy.wait_for_health(compose, "micro-base", "container")
        sleep.assert_not_called()
        run.assert_any_call(*compose, "ps", "--all", "micro-base", check=False)
        run.assert_any_call("docker", "logs", "--tail=200", "container", check=False)
