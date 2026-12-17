import io
import json
import os
import unittest
from unittest.mock import Mock, patch

from scripts import sync_search as sync


class QueueResponse(io.BytesIO):
    status = 200


class RemoteQueueTest(unittest.TestCase):
    @patch("scripts.sync_search.HTTPConnection")
    def test_all_queues_including_unacknowledged_messages(self, connection: Mock) -> None:
        broker = sync.Broker("broker.example.test", "/", "Basic test")
        conn = connection.return_value
        conn.getresponse.side_effect = [
            QueueResponse(json.dumps({
                "name": name, "vhost": "/", "messages": 1, "messages_ready": 0, "consumers": 2,
            }).encode())
            for name in sorted(sync.QUEUES)
        ]
        self.assertEqual(dict.fromkeys(sync.QUEUES, (1, 2)), sync.queue_counts(broker))
        connection.assert_called_once_with(broker.host, 15672, timeout=10)
        self.assertEqual(10, conn.request.call_count)
        for name in sync.QUEUES:
            conn.request.assert_any_call("GET", f"/api/queues/%2F/{name}",
                                         headers={"Authorization": "Basic test"})
        conn.close.assert_called_once()

    @patch("scripts.sync_search.HTTPConnection")
    def test_missing_queue_or_incomplete_stats_cannot_be_treated_as_empty(self, connection: Mock) -> None:
        broker = sync.Broker("broker.example.test", "/", "Basic test")
        for status in (200, 302, 403, 404):
            with self.subTest(status=status):
                response = QueueResponse(json.dumps({
                    "name": min(sync.QUEUES), "vhost": "/", "messages": 0,
                }).encode())
                response.status = status
                connection.return_value.getresponse.return_value = response
                with self.assertRaises(RuntimeError):
                    sync.queue_counts(broker)

    @patch.dict(os.environ, {"RABBITMQ_MONITOR_USER": "reader", "RABBITMQ_MONITOR_PASSWORD": "test"})
    def test_monitor_credentials_take_precedence_and_are_not_logged(self) -> None:
        broker = sync.Broker.from_environment({"spring.rabbitmq.host": "wg-router"})
        self.assertEqual("Basic cmVhZGVyOnRlc3Q=", broker.authorization)
        self.assertNotIn(broker.authorization, repr(broker))


class RemoteCutoverTest(unittest.TestCase):
    @patch.dict(os.environ, {}, clear=True)
    @patch("scripts.sync_search.up")
    @patch("scripts.sync_search.request")
    @patch("scripts.sync_search.queue_counts")
    @patch("scripts.sync_search.source_status", return_value={})
    @patch("scripts.sync_search.wait_ready", return_value="http://blog")
    @patch("scripts.sync_search.output")
    def test_unhealthy_remote_observe_stops_before_maintenance(
        self, output: Mock, ready: Mock, status: Mock, queues: Mock, request: Mock, up: Mock,
    ) -> None:
        output.return_value = json.dumps({"services": {"micro-search-rs": {"environment": {
            "spring.rabbitmq.host": "wg-router",
            "spring.rabbitmq.username": "user",
            "spring.rabbitmq.password": "test",
            "management.opentelemetry.logging.export.otlp.endpoint":
                "http://wg-router:5080/api/default/v1/logs",
        }}}})
        request.return_value = {"status": "unavailable"}
        args = sync.Arguments(apply=True, first_release=True)
        with self.assertRaisesRegex(RuntimeError, "OpenObserve"):
            sync.synchronize(args)
        request.assert_called_once_with("http://wg-router:5080/healthz", timeout=5)
        up.assert_not_called()
        self.assertEqual("wg-router", queues.call_args.args[0].host)
        self.assertEqual(1, output.call_count)
