from __future__ import annotations

from collections import OrderedDict
from dataclasses import dataclass
import threading
from typing import Callable, Generic, TypeVar


ValueT = TypeVar("ValueT")


@dataclass
class CacheLookup(Generic[ValueT]):
    value: ValueT
    source: str
    size: int


class _PendingValue(Generic[ValueT]):
    def __init__(self) -> None:
        self.event = threading.Event()
        self.value: ValueT | None = None
        self.error: BaseException | None = None


class ConcurrentLruCache(Generic[ValueT]):
    def __init__(self, max_size: int = 256) -> None:
        self._max_size = max(1, max_size)
        self._lock = threading.Lock()
        self._values: OrderedDict[str, ValueT] = OrderedDict()
        self._pending: dict[str, _PendingValue[ValueT]] = {}
        self._hits = 0
        self._misses = 0
        self._shared_waits = 0

    @property
    def max_size(self) -> int:
        return self._max_size

    def get_or_compute(
        self,
        key: str,
        factory: Callable[[], ValueT],
    ) -> CacheLookup[ValueT]:
        with self._lock:
            if key in self._values:
                value = self._values.pop(key)
                self._values[key] = value
                self._hits += 1
                return CacheLookup(value=value, source="hit", size=len(self._values))

            pending = self._pending.get(key)
            if pending is None:
                pending = _PendingValue[ValueT]()
                self._pending[key] = pending
                self._misses += 1
                owner = True
            else:
                self._shared_waits += 1
                owner = False

        if owner:
            try:
                value = factory()
            except BaseException as exc:
                with self._lock:
                    pending.error = exc
                    self._pending.pop(key, None)
                    pending.event.set()
                raise

            with self._lock:
                self._values[key] = value
                while len(self._values) > self._max_size:
                    self._values.popitem(last=False)
                pending.value = value
                self._pending.pop(key, None)
                pending.event.set()
                return CacheLookup(
                    value=value,
                    source="miss",
                    size=len(self._values),
                )

        pending.event.wait()
        if pending.error is not None:
            raise pending.error
        if pending.value is None:
            raise RuntimeError(f"cache wait completed without a value for key={key!r}")
        with self._lock:
            if key in self._values:
                value = self._values.pop(key)
                self._values[key] = value
                size = len(self._values)
            else:
                value = pending.value
                size = len(self._values)
        return CacheLookup(value=value, source="shared", size=size)

    def snapshot(self) -> dict[str, float | int]:
        with self._lock:
            total = self._hits + self._misses
            hit_rate = self._hits / total if total else 0.0
            return {
                "size": len(self._values),
                "maxSize": self._max_size,
                "hits": self._hits,
                "misses": self._misses,
                "sharedWaits": self._shared_waits,
                "hitRate": round(hit_rate, 6),
                "pendingKeys": len(self._pending),
            }

    def clear(self) -> None:
        with self._lock:
            self._values.clear()
            self._pending.clear()
            self._hits = 0
            self._misses = 0
            self._shared_waits = 0
