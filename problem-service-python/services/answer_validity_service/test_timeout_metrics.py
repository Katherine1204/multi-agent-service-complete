import asyncio
import json
import unittest
from unittest.mock import patch

from services.answer_validity_service.app import main as validity_main
from services.common.metrics import MetricsRegistry


class AnswerValidityTimeoutMetricsTest(unittest.IsolatedAsyncioTestCase):
    def build_item(self) -> dict[str, str]:
        return {
            validity_main.KEY_TARGET_PROBLEM: "problem",
            validity_main.KEY_ANSWER: "answer",
            validity_main.KEY_RAW_SUMMARY: "summary",
            validity_main.KEY_EXPLAIN: "explain",
        }

    @staticmethod
    def decode_response(response) -> dict:
        return json.loads(response.body.decode("utf-8"))

    async def test_validate_timeout_falls_back_to_mock_and_records_metrics(self) -> None:
        registry = MetricsRegistry("answer_validity_service_test")
        expected_data = [{"status": "timeout-fallback"}]

        async def raise_timeout(*_args, **_kwargs):
            raise asyncio.TimeoutError()

        with (
            patch.object(validity_main, "SERVICE_METRICS", registry),
            patch.object(validity_main.SETTINGS, "mode", "hf"),
            patch.object(validity_main.SETTINGS, "return_raw", False),
            patch.object(validity_main.SETTINGS, "execution_timeout_seconds", 0.01),
            patch.object(
                validity_main,
                "hf_execution_state",
                return_value={
                    "effectiveMode": "hf",
                    "warning": "",
                    "torchAvailable": True,
                    "cudaAvailable": True,
                    "deviceName": "cuda",
                    "error": None,
                },
            ),
            patch.object(validity_main, "run_blocking_with_timeout", side_effect=raise_timeout),
            patch.object(validity_main, "mock_validate", return_value=(expected_data, [])),
        ):
            response = await validity_main.validate(
                None,
                validity_main.ValidateRequest(items=[self.build_item()]),
            )
            metrics_payload = self.decode_response(validity_main.metrics())

        payload = self.decode_response(response)
        self.assertEqual(0, payload["code"])
        self.assertEqual("mock-answer-validity-timeout-fallback", payload["model"])
        self.assertEqual("hf", payload["effectiveMode"])
        self.assertEqual(expected_data, payload["data"])

        counters = metrics_payload["data"]["counters"]
        nodes = metrics_payload["data"]["nodes"]
        self.assertEqual(1, counters["validate.timeoutFallback"])
        self.assertEqual(1, nodes["validate_hf_inference"]["timeout"])
        self.assertEqual(1, nodes["validate_request"]["success"])

    async def test_validate_runtime_mock_fallback_records_counter(self) -> None:
        registry = MetricsRegistry("answer_validity_service_test")
        expected_data = [{"status": "runtime-fallback"}]
        traces = [{"fallback": True}, {"fallback": False}]

        with (
            patch.object(validity_main, "SERVICE_METRICS", registry),
            patch.object(validity_main.SETTINGS, "mode", "hf"),
            patch.object(validity_main.SETTINGS, "return_raw", True),
            patch.object(
                validity_main,
                "hf_execution_state",
                return_value={
                    "effectiveMode": "mock-fallback",
                    "warning": "runtime fallback",
                    "torchAvailable": False,
                    "cudaAvailable": False,
                    "deviceName": "",
                    "error": "torch missing",
                },
            ),
            patch.object(validity_main, "mock_validate", return_value=(expected_data, traces)),
        ):
            response = await validity_main.validate(
                None,
                validity_main.ValidateRequest(items=[self.build_item()]),
            )
            metrics_payload = self.decode_response(validity_main.metrics())

        payload = self.decode_response(response)
        self.assertEqual(0, payload["code"])
        self.assertEqual("local-heuristic-validity-fallback", payload["model"])
        self.assertEqual("mock-fallback", payload["effectiveMode"])
        self.assertEqual(expected_data, payload["data"])
        self.assertEqual(traces, payload["raw"])

        counters = metrics_payload["data"]["counters"]
        nodes = metrics_payload["data"]["nodes"]
        self.assertEqual(1, counters["validate.runtimeMockFallback"])
        self.assertEqual(1, counters["validate.fallback"])
        self.assertEqual(1, nodes["validate_request"]["success"])


if __name__ == "__main__":
    unittest.main()
