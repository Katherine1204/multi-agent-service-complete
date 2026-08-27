from __future__ import annotations

from collections import defaultdict
from dataclasses import dataclass
import threading
import time
from typing import Any


@dataclass
class NodeMetric:
    calls: int = 0
    success: int = 0
    failure: int = 0
    timeout: int = 0
    total_duration_ms: float = 0.0

    def snapshot(self) -> dict[str, Any]:
        average_duration_ms = (
            self.total_duration_ms / self.calls
            if self.calls
            else 0.0
        )
        return {
            "calls": self.calls,
            "success": self.success,
            "failure": self.failure,
            "timeout": self.timeout,
            "totalDurationMs": round(self.total_duration_ms, 3),
            "averageDurationMs": round(average_duration_ms, 3),
        }


class MetricsRegistry:
    def __init__(self, namespace: str) -> None:
        self._namespace = namespace
        self._lock = threading.Lock()
        self._counters: dict[str, int] = defaultdict(int)
        self._nodes: dict[str, NodeMetric] = defaultdict(NodeMetric)

    def increment(self, counter_name: str, amount: int = 1) -> None:
        if amount == 0:
            return
        with self._lock:
            self._counters[counter_name] += amount

    def record_node(
        self,
        node_name: str,
        *,
        status: str,
        duration_ms: float,
    ) -> None:
        with self._lock:
            metric = self._nodes[node_name]
            metric.calls += 1
            metric.total_duration_ms += max(0.0, duration_ms)
            if status == "success":
                metric.success += 1
            elif status == "timeout":
                metric.timeout += 1
                metric.failure += 1
            else:
                metric.failure += 1

    def snapshot(self) -> dict[str, Any]:
        with self._lock:
            return {
                "namespace": self._namespace,
                "timestampMs": int(time.time() * 1000),
                "counters": dict(sorted(self._counters.items())),
                "nodes": {
                    name: metric.snapshot()
                    for name, metric in sorted(self._nodes.items())
                },
            }
