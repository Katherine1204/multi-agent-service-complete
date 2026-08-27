from __future__ import annotations

import asyncio
from typing import Callable, TypeVar


ResultT = TypeVar("ResultT")


async def run_blocking_with_timeout(
    func: Callable[[], ResultT],
    *,
    timeout_seconds: float,
) -> ResultT:
    if timeout_seconds <= 0:
        return await asyncio.to_thread(func)
    return await asyncio.wait_for(
        asyncio.to_thread(func),
        timeout=max(0.0, timeout_seconds),
    )
