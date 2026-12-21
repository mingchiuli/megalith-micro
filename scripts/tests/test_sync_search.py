import json
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

from scripts import sync_search as sync


class LocalQueueTest(unittest.TestCase):
    broker = sync.Broker("broker-id", "image-id", "search-test")

    @patch("scripts.sync_search.output")
    def test_one_snapshot_includes_unacknowledged_messages(self, output: Mock) -> None:
        rows = [{"name": q, "messages": 1, "messages_ready": 0, "consumers": 2} for q in sync.QUEUES]
        output.return_value = json.dumps(rows + [{"name": "unrelated", "messages": 8, "consumers": 0}])
        self.assertEqual(dict.fromkeys(sync.QUEUES, (1, 2)), sync.queue_counts(self.broker))
        self.assertEqual(1, output.call_count)
        command = output.call_args.args
        self.assertIn("container:broker-id", command)
        self.assertIn("broker-id:ro", command)
        self.assertIn("image-id", command)
        self.assertEqual(("-p", "search-test", "name", "messages", "consumers"), command[-5:])

    @patch("scripts.sync_search.output")
    def test_missing_duplicate_or_invalid_statistics_stop_maintenance(self, output: Mock) -> None:
        rows = [{"name": q, "messages": 0, "consumers": 0} for q in sync.QUEUES]
        for invalid in (rows[:-1], rows + rows[:1], {}, [None],
                        [*rows[:-1], {"name": rows[-1]["name"], "messages": 0}],
                        [*rows[:-1], dict(rows[-1], messages=False)],
                        [*rows[:-1], dict(rows[-1], consumers=-1)]):
            with self.subTest(invalid=invalid):
                output.return_value = json.dumps(invalid)
                with self.assertRaises(RuntimeError):
                    sync.queue_counts(self.broker)

    @patch("scripts.sync_search.output")
    def test_refuse_to_check_the_wrong_broker(self, output: Mock) -> None:
        for host, port in (("other.test", "5672"), ("broker.test", "5673")):
            output.side_effect = ["broker-id", 'image-id {"default":{"Aliases":["broker.test"]}}']
            with self.assertRaisesRegex(RuntimeError, "local RabbitMQ"):
                sync.Broker.local(Path("apps"), {"spring.rabbitmq.host": host, "spring.rabbitmq.port": port})


class RemoteCutoverTest(unittest.TestCase):
    @patch("scripts.sync_search.up")
    @patch("scripts.sync_search.request")
    @patch("scripts.sync_search.queue_counts")
    @patch("scripts.sync_search.source_status", return_value={})
    @patch("scripts.sync_search.wait_ready", return_value="http://blog")
    @patch("scripts.sync_search.output")
    def test_unhealthy_remote_observe_stops_before_maintenance(
        self, output: Mock, ready: Mock, status: Mock, queues: Mock, request: Mock, up: Mock,
    ) -> None:
        output.side_effect = [json.dumps({"services": {"micro-search-rs": {"environment": {
            "SPRING_RABBITMQ_HOST": "broker.test",
            "SPRING_RABBITMQ_VIRTUAL_HOST": "search-test",
            "management.opentelemetry.logging.export.otlp.endpoint":
                "http://wg-router:5080/api/default/v1/logs",
        }}}}), "broker-id", 'image-id {"default":{"Aliases":["broker.test"]}}']
        request.return_value = {"status": "unavailable"}
        args = sync.Arguments(apply=True, first_release=True)
        with self.assertRaisesRegex(RuntimeError, "OpenObserve"):
            sync.synchronize(args)
        request.assert_called_once_with("http://wg-router:5080/healthz", timeout=5)
        up.assert_not_called()
        queues.assert_called_once_with(sync.Broker("broker-id", "image-id", "search-test"))
