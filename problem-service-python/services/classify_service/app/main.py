# -*- coding: utf-8 -*-

from __future__ import annotations

import asyncio
import json
import logging
import math
import os
import re
import threading
import time
from collections import Counter
from concurrent.futures import Executor, Future, ThreadPoolExecutor
from contextlib import asynccontextmanager
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable, Optional, TypeVar

import uvicorn
from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel
from services.common.cache import ConcurrentLruCache
from services.common.metrics import MetricsRegistry
from services.common.text_processing import normalize_for_cache


logging.basicConfig(
    level=getattr(logging, os.getenv("LOG_LEVEL", "INFO").upper(), logging.INFO),
    format="%(asctime)s %(levelname)s %(name)s - %(message)s",
)
logger = logging.getLogger("problem-classify-service")
SERVICE_METRICS = MetricsRegistry("classify_service")


KEY_PROBLEM = "\u95ee\u9898"
KEY_TARGET_PROBLEM = "\u9488\u5bf9\u7684\u95ee\u9898"
KEY_MAJOR_CODE = "\u95ee\u9898\u5927\u7c7b\u7f16\u53f7"
KEY_MAJOR_NAME = "\u95ee\u9898\u5927\u7c7b\u540d\u79f0"
KEY_MINOR_CODE = "\u95ee\u9898\u5c0f\u7c7b\u7f16\u53f7"
KEY_MINOR_NAME = "\u95ee\u9898\u5c0f\u7c7b\u540d\u79f0"
KEY_ANSWER = "\u5ba2\u670d\u56de\u7b54"
KEY_RAW_SUMMARY = "\u539f\u6587\u6458\u8981"
KEY_EXPLAIN = "\u89e3\u91ca"
KEY_CONFIDENCE = "confidence"
KEY_CONFIDENCE_REASON = "confidenceReason"
KEY_REVIEW_STATUS = "reviewStatus"

ALLOWED_CONFIDENCE_LEVELS = frozenset({"high", "medium", "low"})
LOW_CONFIDENCE = "low"
REVIEW_REQUIRED = "\u9700\u4eba\u5de5\u590d\u6838"
DEFAULT_LOW_CONFIDENCE_REASON = "\u5206\u7c7b\u4f9d\u636e\u4e0d\u8db3\u6216\u5b58\u5728\u6b67\u4e49\uff0c\u8bf7\u4eba\u5de5\u6838\u5bf9\u5206\u7c7b\u7ed3\u679c\u3002"
INVALID_CONFIDENCE_REASON = "\u6a21\u578b\u672a\u63d0\u4f9b\u6709\u6548\u7684\u5206\u7c7b\u7f6e\u4fe1\u5ea6\uff0c\u5df2\u6309\u4f4e\u7f6e\u4fe1\u5ea6\u5904\u7406\uff0c\u8bf7\u4eba\u5de5\u6838\u5bf9\u5206\u7c7b\u7ed3\u679c\u3002"
NEW_CATEGORY_CONFIDENCE_REASON = "\u672a\u5339\u914d\u5230\u73b0\u6709\u5206\u7c7b\u77e5\u8bc6\uff0c\u5df2\u5f52\u5165\u65b0\u5206\u7c7b\uff0c\u8bf7\u4eba\u5de5\u786e\u8ba4\u3002"
RAG_ONLY_CONFIDENCE_REASON = "\u5f53\u524d\u5206\u7c7b\u4ec5\u7531\u77e5\u8bc6\u68c0\u7d22\u7ed3\u679c\u751f\u6210\uff0c\u672a\u7ecf\u6a21\u578b\u9ad8\u7f6e\u4fe1\u5ea6\u786e\u8ba4\u3002"
MAX_CONFIDENCE_REASON_LENGTH = 300

KEY_LIST = "\u5f02\u8bae\u5217\u8868"
KEY_CLASSIFY_LIST = "\u5206\u7c7b\u5217\u8868"
KEY_CODE = "\u7f16\u53f7"
KEY_BIG_CODE = "\u5927\u7c7b\u7f16\u53f7"
KEY_SMALL_CODE = "\u5c0f\u7c7b\u7f16\u53f7"
KEY_BIG_TITLE = "\u5927\u7c7b\u6807\u9898"
KEY_SMALL_TITLE = "\u5c0f\u7c7b\u6807\u9898"

CUSTOMER_LABEL = "\u5ba2\u6237"
USER_LABEL = "\u7528\u6237"
SERVICE_LABEL = "\u5ba2\u670d"


class ClassifyRequest(BaseModel):
    info: str = ""
    problem: Optional[str] = None
    problems: Optional[Any] = None


def env_bool(name: str, default: bool) -> bool:
    value = os.getenv(name)
    if value is None:
        return default
    return value.strip().lower() in {"1", "true", "yes", "on"}


def default_adapter_dir() -> str:
    candidates = [
        r"E:\hangdong_tool\model\classification",
        r"E:\hangdong_tool\model\classifacation",
    ]
    for candidate in candidates:
        if Path(candidate).exists():
            return candidate
    return candidates[0]


class Settings:
    mode = os.getenv("CLASSIFIER_MODE", "mock").strip().lower()
    host = os.getenv("HOST", "127.0.0.1")
    port = int(os.getenv("PORT", "9002"))
    base_model_dir = os.getenv("BASE_MODEL_DIR", "").strip()
    adapter_dir = os.getenv("ADAPTER_DIR", default_adapter_dir()).strip()
    knowledge_dir = os.getenv("KNOWLEDGE_DIR", "").strip()
    rag_top_k = int(os.getenv("RAG_TOP_K", "3"))
    rag_min_score = float(os.getenv("RAG_MIN_SCORE", "1.0"))
    rag_context_limit = int(os.getenv("RAG_CONTEXT_LIMIT", "3000"))
    max_new_tokens = int(os.getenv("MAX_NEW_TOKENS", "384"))
    temperature = float(os.getenv("TEMPERATURE", "0.0"))
    top_p = float(os.getenv("TOP_P", "1.0"))
    trust_remote_code = env_bool("TRUST_REMOTE_CODE", True)
    return_raw = env_bool("RETURN_RAW", False)
    torch_dtype = os.getenv("TORCH_DTYPE", "auto").strip().lower()
    max_retries = int(os.getenv("MAX_RETRIES", "1"))
    hf_allow_cpu = env_bool("HF_ALLOW_CPU", False)
    rag_cache_size = int(os.getenv("RAG_CACHE_SIZE", "512"))


SETTINGS = Settings()

MAX_PARALLEL_RAG_PROBLEMS = 4
MAX_QUEUED_RAG_PROBLEMS = 4
MAX_PARALLEL_REQUESTS = 8
MAX_QUEUED_REQUESTS = 8
MAX_HF_BATCH_SIZE = 2
RAG_SUBMIT_TIMEOUT_SECONDS = 1.0
REQUEST_ADMISSION_TIMEOUT_SECONDS = 0.5
CLASSIFICATION_EXECUTION_TIMEOUT_SECONDS = 110.0

InputT = TypeVar("InputT")
ResultT = TypeVar("ResultT")


class ClassificationOverloadedError(RuntimeError):
    """Raised when bounded classification capacity cannot be acquired in time."""


class ClassificationExecutionTimeoutError(TimeoutError):
    """Raised when a classification task exceeds its request deadline."""


class BoundedExecutor(Executor):
    def __init__(
        self,
        max_workers: int,
        max_queued_tasks: int,
        thread_name_prefix: str,
        submit_timeout_seconds: float = RAG_SUBMIT_TIMEOUT_SECONDS,
    ) -> None:
        self._executor = ThreadPoolExecutor(
            max_workers=max_workers,
            thread_name_prefix=thread_name_prefix,
        )
        self._capacity = threading.BoundedSemaphore(max_workers + max_queued_tasks)
        self._submit_timeout_seconds = max(0.0, submit_timeout_seconds)

    def submit(
        self,
        function: Callable[..., ResultT],
        /,
        *args: Any,
        **kwargs: Any,
    ) -> Future[ResultT]:
        acquired = self._capacity.acquire(timeout=self._submit_timeout_seconds)
        if not acquired:
            raise ClassificationOverloadedError(
                "classification worker capacity is exhausted"
            )
        try:
            future = self._executor.submit(function, *args, **kwargs)
        except BaseException:
            self._capacity.release()
            raise
        future.add_done_callback(lambda _future: self._capacity.release())
        return future

    def shutdown(self, wait: bool = True, *, cancel_futures: bool = False) -> None:
        self._executor.shutdown(wait=wait, cancel_futures=cancel_futures)


RAG_CLASSIFICATION_EXECUTOR = BoundedExecutor(
    max_workers=MAX_PARALLEL_RAG_PROBLEMS,
    max_queued_tasks=MAX_QUEUED_RAG_PROBLEMS,
    thread_name_prefix="problem-rag",
)
CLASSIFICATION_REQUEST_EXECUTOR = ThreadPoolExecutor(
    max_workers=MAX_PARALLEL_REQUESTS,
    thread_name_prefix="classification-request",
)
CLASSIFICATION_REQUEST_SLOTS = asyncio.BoundedSemaphore(
    MAX_PARALLEL_REQUESTS + MAX_QUEUED_REQUESTS
)


@asynccontextmanager
async def app_lifespan(_app: FastAPI):
    try:
        yield
    finally:
        CLASSIFICATION_REQUEST_EXECUTOR.shutdown(wait=True, cancel_futures=True)
        RAG_CLASSIFICATION_EXECUTOR.shutdown(wait=True, cancel_futures=True)


app = FastAPI(
    title="Problem Classify Service",
    version="2.0.0",
    lifespan=app_lifespan,
)


async def run_blocking_classification(
    function: Callable[..., ResultT],
    *args: Any,
    admission_timeout_seconds: float = REQUEST_ADMISSION_TIMEOUT_SECONDS,
    execution_timeout_seconds: float = CLASSIFICATION_EXECUTION_TIMEOUT_SECONDS,
) -> ResultT:
    request_slots = CLASSIFICATION_REQUEST_SLOTS
    try:
        await asyncio.wait_for(
            request_slots.acquire(),
            timeout=max(0.0, admission_timeout_seconds),
        )
    except asyncio.TimeoutError as exc:
        raise ClassificationOverloadedError(
            "classification request capacity is exhausted"
        ) from exc

    loop = asyncio.get_running_loop()
    try:
        worker_future = CLASSIFICATION_REQUEST_EXECUTOR.submit(function, *args)
    except BaseException:
        request_slots.release()
        raise

    def release_slot(_future: Future[ResultT]) -> None:
        try:
            loop.call_soon_threadsafe(request_slots.release)
        except RuntimeError:
            # The event loop is already closed, so this request slot is no longer usable.
            pass

    worker_future.add_done_callback(release_slot)
    async_future = asyncio.wrap_future(worker_future, loop=loop)
    try:
        done, _ = await asyncio.wait(
            {async_future},
            timeout=max(0.0, execution_timeout_seconds),
        )
    except asyncio.CancelledError:
        worker_future.cancel()
        async_future.add_done_callback(consume_abandoned_future)
        raise

    if async_future not in done:
        worker_future.cancel()
        async_future.add_done_callback(consume_abandoned_future)
        raise ClassificationExecutionTimeoutError(
            "classification execution deadline exceeded"
        )
    return async_future.result()


def consume_abandoned_future(future: asyncio.Future[Any]) -> None:
    if future.cancelled():
        return
    try:
        future.exception()
    except (asyncio.CancelledError, Exception):
        pass


def parallel_map_ordered(
    executor: Executor,
    worker: Callable[[InputT], ResultT],
    items: list[InputT],
) -> list[ResultT]:
    if not items:
        return []

    futures: list[Future[ResultT]] = []
    try:
        for item in items:
            futures.append(executor.submit(worker, item))
        return [future.result() for future in futures]
    except Exception:
        for future in futures:
            future.cancel()
        raise


def torch_runtime_info() -> dict[str, Any]:
    try:
        import torch
    except Exception as exc:
        return {
            "torchAvailable": False,
            "cudaAvailable": False,
            "deviceName": "",
            "error": str(exc),
        }

    cuda_available = bool(torch.cuda.is_available())
    device_name = ""
    if cuda_available:
        try:
            device_name = str(torch.cuda.get_device_name(0))
        except Exception:
            device_name = "cuda"

    return {
        "torchAvailable": True,
        "cudaAvailable": cuda_available,
        "deviceName": device_name,
        "error": None,
    }


def hf_execution_state() -> dict[str, Any]:
    runtime = torch_runtime_info()
    effective_mode = SETTINGS.mode
    warning = ""

    if SETTINGS.mode == "hf":
        if not runtime["torchAvailable"]:
            effective_mode = "rag-fallback"
            warning = "torch is unavailable, falling back to retrieval-only classification"
        elif not runtime["cudaAvailable"] and not SETTINGS.hf_allow_cpu:
            effective_mode = "rag-fallback"
            warning = "CUDA is unavailable, falling back to retrieval-only classification"
        elif not runtime["cudaAvailable"] and SETTINGS.hf_allow_cpu:
            effective_mode = "hf-cpu"
            warning = "CUDA is unavailable, hf classifier will run on CPU and may be very slow"

    return {
        "effectiveMode": effective_mode,
        "warning": warning,
        **runtime,
    }


def json_utf8_response(
    payload: dict[str, Any],
    *,
    status_code: int = 200,
    headers: Optional[dict[str, str]] = None,
) -> JSONResponse:
    response_headers = {"Content-Type": "application/json; charset=utf-8"}
    if headers:
        response_headers.update(headers)
    return JSONResponse(
        content=payload,
        status_code=status_code,
        media_type="application/json",
        headers=response_headers,
    )


def clean_result(raw: Optional[str]) -> Optional[str]:
    if raw is None:
        return None
    cleaned = raw.strip()
    if not cleaned:
        return None

    if cleaned.startswith("```"):
        first_line_break = cleaned.find("\n")
        if first_line_break > 0:
            cleaned = cleaned[first_line_break + 1:]
        if cleaned.endswith("```"):
            cleaned = cleaned[:-3]
        cleaned = cleaned.strip()

    if "<" in cleaned and ">" in cleaned:
        cleaned = re.sub(r"<[^>]+>", "", cleaned).strip()

    first_object = cleaned.find("{")
    first_array = cleaned.find("[")
    starts = [index for index in (first_object, first_array) if index >= 0]
    if not starts:
        return None

    cleaned = cleaned[min(starts):].strip()
    if not (cleaned.startswith("{") or cleaned.startswith("[")):
        return None
    return cleaned


def clean_json_text(text: str) -> str:
    cleaned = text.strip()
    cleaned = re.sub(r"^```json\s*", "", cleaned, flags=re.IGNORECASE)
    cleaned = re.sub(r"^```\s*", "", cleaned)
    cleaned = re.sub(r"\s*```$", "", cleaned)
    return cleaned


def extract_first_json_block(text: str) -> str:
    if not text:
        return ""

    start = -1
    stack: list[str] = []
    in_string = False
    escape = False

    for index, ch in enumerate(text):
        if start < 0 and ch in "[{":
            start = index
            stack.append("]" if ch == "[" else "}")
            continue
        if start < 0:
            continue

        if in_string:
            if escape:
                escape = False
            elif ch == "\\":
                escape = True
            elif ch == '"':
                in_string = False
            continue

        if ch == '"':
            in_string = True
            continue

        if ch in "[{":
            stack.append("]" if ch == "[" else "}")
            continue

        if ch in "]}":
            if not stack or ch != stack[-1]:
                continue
            stack.pop()
            if not stack:
                return text[start:index + 1]

    return text


def normalize_json_like_text(text: str) -> str:
    normalized = text
    replacements = {
        "\u201c": '"',
        "\u201d": '"',
        "\u2018": "'",
        "\u2019": "'",
        "\u3000": " ",
    }
    for old, new in replacements.items():
        normalized = normalized.replace(old, new)
    return normalized


def collect_nested_object_snippets(text: str) -> list[str]:
    snippets: list[str] = []
    starts: list[int] = []
    in_string = False
    escape = False

    for index, ch in enumerate(text):
        if in_string:
            if escape:
                escape = False
            elif ch == "\\":
                escape = True
            elif ch == '"':
                in_string = False
            continue

        if ch == '"':
            in_string = True
            continue

        if ch == "{":
            starts.append(index)
            continue

        if ch == "}" and starts:
            start = starts.pop()
            snippets.append(text[start:index + 1])

    return snippets


def first_non_blank(*values: Any) -> str:
    for value in values:
        text = str(value or "").strip()
        if text:
            return text
    return ""


def first_non_blank_text(*values: Any) -> str:
    for value in values:
        if isinstance(value, str) and value.strip():
            return value
    return ""


def normalize_confidence(value: Any) -> str:
    confidence = str(value or "").strip().lower()
    if confidence in ALLOWED_CONFIDENCE_LEVELS:
        return confidence
    return LOW_CONFIDENCE


def is_valid_confidence(value: Any) -> bool:
    return str(value or "").strip().lower() in ALLOWED_CONFIDENCE_LEVELS


def is_new_classification(record: dict[str, Any]) -> bool:
    return (
        str(record.get(KEY_MAJOR_CODE, "") or "").strip() == "00"
        or str(record.get(KEY_MINOR_CODE, "") or "").strip() == "000"
        or str(record.get(KEY_MAJOR_NAME, "") or "").strip() == "\u65b0\u5206\u7c7b"
        or str(record.get(KEY_MINOR_NAME, "") or "").strip() == "\u65b0\u5206\u7c7b"
    )


def record_confidence(record: dict[str, Any]) -> str:
    if is_new_classification(record):
        return LOW_CONFIDENCE
    return normalize_confidence(record.get(KEY_CONFIDENCE))


def normalize_confidence_reason(
    value: Any,
    confidence: str,
    *,
    valid_confidence: bool,
    new_classification: bool,
) -> str:
    if confidence != LOW_CONFIDENCE:
        return ""
    if new_classification:
        return NEW_CATEGORY_CONFIDENCE_REASON
    if not valid_confidence:
        return INVALID_CONFIDENCE_REASON

    if not isinstance(value, str):
        return DEFAULT_LOW_CONFIDENCE_REASON
    reason = " ".join(value.split())
    reason = reason[:MAX_CONFIDENCE_REASON_LENGTH]
    return reason or DEFAULT_LOW_CONFIDENCE_REASON


def finalize_classification_results(records: list[dict[str, str]]) -> list[dict[str, str]]:
    finalized_records: list[dict[str, str]] = []
    for record in records:
        finalized = dict(record)
        valid_confidence = is_valid_confidence(finalized.get(KEY_CONFIDENCE))
        new_classification = is_new_classification(finalized)
        confidence = record_confidence(finalized)
        finalized[KEY_CONFIDENCE] = confidence
        finalized[KEY_CONFIDENCE_REASON] = normalize_confidence_reason(
            finalized.get(KEY_CONFIDENCE_REASON),
            confidence,
            valid_confidence=valid_confidence,
            new_classification=new_classification,
        )
        finalized[KEY_REVIEW_STATUS] = REVIEW_REQUIRED if confidence == LOW_CONFIDENCE else ""
        finalized_records.append(finalized)
    return finalized_records


def canonical_problem_item(item: Any) -> dict[str, str]:
    if not isinstance(item, dict):
        return {KEY_PROBLEM: "", KEY_RAW_SUMMARY: "", KEY_EXPLAIN: ""}
    return {
        KEY_PROBLEM: first_non_blank(item.get(KEY_PROBLEM), item.get("\u95ee\u9898\u5185\u5bb9"), item.get(KEY_TARGET_PROBLEM)),
        KEY_RAW_SUMMARY: first_non_blank(item.get(KEY_RAW_SUMMARY), item.get("\u539f\u6587\u6458\u8981\u5185\u5bb9"), item.get("\u6458\u8981"), item.get("\u539f\u6587")),
        KEY_EXPLAIN: first_non_blank(item.get(KEY_EXPLAIN), item.get("\u89e3\u8bfb"), item.get("\u5206\u6790"), item.get("\u8bf4\u660e")),
    }


def normalize_problem_payload(payload: Any) -> list[dict[str, str]]:
    if payload is None:
        return []
    if isinstance(payload, str):
        cleaned = clean_result(payload)
        if cleaned is None:
            return []
        try:
            payload = json.loads(cleaned)
        except Exception:
            return []

    if isinstance(payload, dict) and KEY_LIST in payload:
        payload = payload[KEY_LIST]

    if isinstance(payload, dict):
        payload = [payload]

    if not isinstance(payload, list):
        return []

    normalized: list[dict[str, str]] = []
    for item in payload:
        canonical = canonical_problem_item(item)
        if any(canonical.values()):
            normalized.append(canonical)
    return normalized


def normalize_classify_result(
    payload: Any,
    fallback_problem: Optional[dict[str, str]] = None,
) -> list[dict[str, str]]:
    if payload is None:
        return []
    if isinstance(payload, str):
        cleaned = clean_result(payload)
        if cleaned is None:
            return []
        try:
            payload = json.loads(cleaned)
        except Exception:
            return []

    if isinstance(payload, dict):
        if KEY_CLASSIFY_LIST in payload:
            payload = payload[KEY_CLASSIFY_LIST]
        elif "data" in payload and isinstance(payload["data"], (list, dict)):
            payload = payload["data"]
        else:
            payload = [payload]

    if not isinstance(payload, list):
        return []

    fallback_problem = fallback_problem or {KEY_PROBLEM: "", KEY_RAW_SUMMARY: "", KEY_EXPLAIN: ""}
    normalized: list[dict[str, str]] = []
    for item in payload:
        if not isinstance(item, dict):
            continue
        classification_fields = (
            item.get(KEY_MAJOR_CODE),
            item.get("\u5927\u7c7b\u7f16\u53f7"),
            item.get("\u4e00\u7ea7\u5206\u7c7b\u7f16\u53f7"),
            item.get(KEY_MAJOR_NAME),
            item.get("\u5927\u7c7b\u540d\u79f0"),
            item.get("\u4e00\u7ea7\u5206\u7c7b\u540d\u79f0"),
            item.get(KEY_MINOR_CODE),
            item.get("\u5c0f\u7c7b\u7f16\u53f7"),
            item.get("\u4e8c\u7ea7\u5206\u7c7b\u7f16\u53f7"),
            item.get(KEY_MINOR_NAME),
            item.get("\u5c0f\u7c7b\u540d\u79f0"),
            item.get("\u4e8c\u7ea7\u5206\u7c7b\u540d\u79f0"),
        )
        if not any(str(value or "").strip() for value in classification_fields):
            continue

        raw_confidence = item.get(KEY_CONFIDENCE)
        valid_confidence = is_valid_confidence(raw_confidence)
        record = {
            KEY_TARGET_PROBLEM: first_non_blank(item.get(KEY_TARGET_PROBLEM), item.get(KEY_PROBLEM), item.get("\u95ee\u9898\u5185\u5bb9"), fallback_problem.get(KEY_PROBLEM)),
            KEY_MAJOR_CODE: first_non_blank(item.get(KEY_MAJOR_CODE), item.get("\u5927\u7c7b\u7f16\u53f7"), item.get("\u4e00\u7ea7\u5206\u7c7b\u7f16\u53f7"), "00"),
            KEY_MAJOR_NAME: first_non_blank(item.get(KEY_MAJOR_NAME), item.get("\u5927\u7c7b\u540d\u79f0"), item.get("\u4e00\u7ea7\u5206\u7c7b\u540d\u79f0"), "\u65b0\u5206\u7c7b"),
            KEY_MINOR_CODE: first_non_blank(item.get(KEY_MINOR_CODE), item.get("\u5c0f\u7c7b\u7f16\u53f7"), item.get("\u4e8c\u7ea7\u5206\u7c7b\u7f16\u53f7"), "000"),
            KEY_MINOR_NAME: first_non_blank(item.get(KEY_MINOR_NAME), item.get("\u5c0f\u7c7b\u540d\u79f0"), item.get("\u4e8c\u7ea7\u5206\u7c7b\u540d\u79f0"), "\u65b0\u5206\u7c7b"),
            KEY_ANSWER: first_non_blank(item.get(KEY_ANSWER), item.get("\u5ba2\u670d\u56de\u590d"), item.get("\u56de\u7b54")),
            KEY_RAW_SUMMARY: first_non_blank(item.get(KEY_RAW_SUMMARY), item.get("\u539f\u6587\u6458\u8981\u5185\u5bb9"), item.get("\u6458\u8981"), fallback_problem.get(KEY_RAW_SUMMARY)),
            KEY_EXPLAIN: first_non_blank(item.get(KEY_EXPLAIN), item.get("\u89e3\u8bfb"), item.get("\u5206\u6790"), item.get("\u8bf4\u660e"), fallback_problem.get(KEY_EXPLAIN)),
            KEY_CONFIDENCE: normalize_confidence(raw_confidence),
        }
        record[KEY_CONFIDENCE] = record_confidence(record)
        record[KEY_CONFIDENCE_REASON] = normalize_confidence_reason(
            first_non_blank_text(
                item.get(KEY_CONFIDENCE_REASON),
                item.get("\u4f4e\u7f6e\u4fe1\u5ea6\u89e3\u91ca")
            ),
            record[KEY_CONFIDENCE],
            valid_confidence=valid_confidence,
            new_classification=is_new_classification(record),
        )
        if any(record.values()):
            normalized.append(record)
    return normalized


def salvage_classification_items(
    text: str,
    fallback_problem: Optional[dict[str, str]] = None,
) -> list[dict[str, str]]:
    normalized_text = normalize_json_like_text(text)
    salvaged: list[dict[str, str]] = []
    seen: set[tuple[str, str, str, str]] = set()

    for snippet in collect_nested_object_snippets(normalized_text):
        try:
            parsed = json.loads(snippet)
        except Exception:
            continue

        for item in normalize_classify_result([parsed], fallback_problem):
            key = (
                item.get(KEY_TARGET_PROBLEM, ""),
                item.get(KEY_MAJOR_CODE, ""),
                item.get(KEY_MINOR_CODE, ""),
                item.get(KEY_ANSWER, ""),
            )
            if key in seen:
                continue
            seen.add(key)
            salvaged.append(item)

    return salvaged


def normalize_problem_input(
    problem: Optional[str],
    problems: Optional[Any],
) -> tuple[str, list[dict[str, str]]]:
    problem_text = str(problem or "").strip()
    if problems is not None:
        normalized = normalize_problem_payload(problems)
        if normalized:
            if not problem_text:
                problem_text = json.dumps(problems, ensure_ascii=False)
            return problem_text, normalized

    if problem_text:
        normalized = normalize_problem_payload(problem_text)
        return problem_text, normalized

    return "", []


def split_dialogue(info: str) -> list[dict[str, Any]]:
    compact = info.replace("\r\n", "\n").replace("\r", "\n")
    pattern = re.compile(
        r"(\u5ba2\u670d|\u5ba2\u6237|\u7528\u6237)[:\uff1a]\s*(.*?)(?=\n(?:\u5ba2\u670d|\u5ba2\u6237|\u7528\u6237)[:\uff1a]|$)",
        re.S,
    )
    segments: list[dict[str, Any]] = []

    for order, match in enumerate(pattern.finditer(compact)):
        speaker = match.group(1).strip()
        text = match.group(2).strip()
        if text:
            segments.append({"speaker": speaker, "text": text, "order": order})

    return segments


def tokenize_text(text: str) -> Counter[str]:
    lowered = text.lower()
    tokens: list[str] = []

    for token in re.findall(r"[a-z0-9]{2,}", lowered):
        tokens.append(token)

    for chunk in re.findall(r"[\u4e00-\u9fff]{2,}", text):
        tokens.append(chunk)
        for size in (2, 3, 4):
            if len(chunk) < size:
                continue
            for index in range(len(chunk) - size + 1):
                tokens.append(chunk[index:index + size])

    return Counter(tokens)


@dataclass
class KnowledgeItem:
    code: str
    major_code: str
    minor_code: str
    major_title: str
    minor_title: str
    source: str
    body: str
    retrieval_text: str
    token_counts: Counter[str] = field(default_factory=Counter)


@dataclass
class RetrievalHit:
    item: KnowledgeItem
    score: float


@dataclass
class PreparedClassification:
    problem_item: dict[str, str]
    hits: list[RetrievalHit]
    query: str


def resolve_knowledge_dir() -> Optional[Path]:
    candidates: list[Path] = []

    if SETTINGS.knowledge_dir:
        candidates.append(Path(SETTINGS.knowledge_dir))

    here = Path(__file__).resolve()
    candidates.extend([
        here.parents[1] / "knowledge" / "CustomerObjectionClassification-md",
        here.parents[1] / "document" / "CustomerObjectionClassification-md",
        Path.cwd() / "document" / "CustomerObjectionClassification-md",
        Path.cwd() / "src" / "main" / "resources" / "document" / "CustomerObjectionClassification-md",
        Path(r"D:\project\mutliAgent\multi-agent-service\src\main\resources\document\CustomerObjectionClassification-md"),
    ])

    seen: set[str] = set()
    for candidate in candidates:
        normalized = str(candidate.resolve()) if candidate.exists() else str(candidate)
        if normalized in seen:
            continue
        seen.add(normalized)
        if candidate.exists() and candidate.is_dir():
            return candidate
    return None


class KnowledgeRetriever:
    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._loaded = False
        self._knowledge_dir: Optional[Path] = None
        self._load_error: Optional[str] = None
        self._items: list[KnowledgeItem] = []
        self._idf: dict[str, float] = {}
        self._query_cache: ConcurrentLruCache[list[RetrievalHit]] = ConcurrentLruCache(
            SETTINGS.rag_cache_size
        )

    @property
    def loaded(self) -> bool:
        return self._loaded

    @property
    def knowledge_dir(self) -> Optional[str]:
        return str(self._knowledge_dir) if self._knowledge_dir else None

    @property
    def load_error(self) -> Optional[str]:
        return self._load_error

    @property
    def item_count(self) -> int:
        return len(self._items)

    @property
    def cache_snapshot(self) -> dict[str, float | int]:
        return self._query_cache.snapshot()

    def ensure_loaded(self) -> None:
        if self._loaded:
            return
        with self._lock:
            if self._loaded:
                return
            try:
                knowledge_dir = resolve_knowledge_dir()
                if knowledge_dir is None:
                    raise FileNotFoundError("classification knowledge directory not found")

                items: list[KnowledgeItem] = []
                for path in sorted(knowledge_dir.glob("Classification-*.md")):
                    items.extend(self._parse_markdown_file(path))

                if not items:
                    raise ValueError(f"no knowledge entries found in {knowledge_dir}")

                doc_freq: Counter[str] = Counter()
                for item in items:
                    item.token_counts = tokenize_text(item.retrieval_text)
                    for token in item.token_counts.keys():
                        doc_freq[token] += 1

                total_docs = len(items)
                idf = {
                    token: math.log((total_docs + 1.0) / (df + 0.5)) + 1.0
                    for token, df in doc_freq.items()
                }

                self._items = items
                self._idf = idf
                self._knowledge_dir = knowledge_dir
                self._load_error = None
                self._loaded = True
                self._query_cache.clear()
                logger.info("knowledge retriever loaded %s entries from %s", len(items), knowledge_dir)
            except Exception as exc:
                self._load_error = str(exc)
                logger.exception("failed to load classification knowledge")
                raise

    def _parse_markdown_file(self, path: Path) -> list[KnowledgeItem]:
        text = path.read_text(encoding="utf-8")
        sections = [section.strip() for section in re.split(r"\n-{3,}\n", text) if section.strip()]
        items: list[KnowledgeItem] = []

        for section in sections:
            header = ""
            header_match = re.search(r"^###\s*(.+)$", section, flags=re.M)
            if header_match:
                header = header_match.group(1).strip()

            fields: dict[str, str] = {}
            for line in section.splitlines():
                match = re.match(r"^-\s*([^:：]+)\s*[:：]\s*(.+?)\s*$", line.strip())
                if not match:
                    continue
                fields[match.group(1).strip()] = match.group(2).strip()

            code = fields.get(KEY_CODE, "")
            major_code = fields.get(KEY_BIG_CODE, "")
            minor_code = fields.get(KEY_SMALL_CODE, "")
            major_title = fields.get(KEY_BIG_TITLE, header)
            minor_title = fields.get(KEY_SMALL_TITLE, "")
            if not major_code or not minor_code or not major_title or not minor_title:
                continue

            retrieval_text = "\n".join([
                header,
                f"{KEY_CODE}: {code}",
                f"{KEY_BIG_CODE}: {major_code}",
                f"{KEY_SMALL_CODE}: {minor_code}",
                f"{KEY_BIG_TITLE}: {major_title}",
                f"{KEY_SMALL_TITLE}: {minor_title}",
                section,
            ])
            items.append(
                KnowledgeItem(
                    code=code,
                    major_code=major_code,
                    minor_code=minor_code,
                    major_title=major_title,
                    minor_title=minor_title,
                    source=path.name,
                    body=section,
                    retrieval_text=retrieval_text,
                )
            )

        return items

    def _retrieve_uncached(
        self,
        query_text: str,
        top_k: int,
    ) -> list[RetrievalHit]:
        query_counts = tokenize_text(query_text)
        if not query_counts:
            return []

        hits: list[RetrievalHit] = []
        for item in self._items:
            overlap = set(query_counts.keys()) & set(item.token_counts.keys())
            if not overlap:
                continue

            score = 0.0
            for token in overlap:
                score += self._idf.get(token, 1.0) * min(query_counts[token], item.token_counts[token])

            minor_title_no_desc = re.split(r"[:：]", item.minor_title, maxsplit=1)[0].strip()
            if minor_title_no_desc and minor_title_no_desc in query_text:
                score += 6.0
            if item.major_title and item.major_title in query_text:
                score += 4.0

            problem_core = first_non_blank(query_text[:120])
            if problem_core and problem_core.lower() in item.retrieval_text.lower():
                score += 2.0

            if score > 0:
                hits.append(RetrievalHit(item=item, score=score))

        hits.sort(key=lambda hit: hit.score, reverse=True)
        return hits[:top_k]

    def retrieve(
        self,
        query_text: str,
        top_k: Optional[int] = None,
    ) -> list[RetrievalHit]:
        self.ensure_loaded()
        resolved_top_k = top_k or SETTINGS.rag_top_k
        cache_key = f"{resolved_top_k}:{normalize_for_cache(query_text)}"
        started_at = time.time()
        lookup = self._query_cache.get_or_compute(
            cache_key,
            lambda: self._retrieve_uncached(query_text, resolved_top_k),
        )
        if lookup.source == "hit":
            SERVICE_METRICS.increment("rag.cache.hit")
        elif lookup.source == "shared":
            SERVICE_METRICS.increment("rag.cache.sharedWait")
        else:
            SERVICE_METRICS.increment("rag.cache.miss")
        SERVICE_METRICS.record_node(
            "rag_retrieve",
            status="success",
            duration_ms=(time.time() - started_at) * 1000,
        )
        logger.info(
            "rag retrieve cache_source=%s cache_size=%s query_preview=%s",
            lookup.source,
            lookup.size,
            query_text[:120],
        )
        return lookup.value


KNOWLEDGE_RETRIEVER = KnowledgeRetriever()


def retrieval_query(info: str, problem_item: dict[str, str]) -> str:
    return "\n".join([
        problem_item.get(KEY_PROBLEM, ""),
        problem_item.get(KEY_RAW_SUMMARY, ""),
        problem_item.get(KEY_EXPLAIN, ""),
        info[:300],
    ])


def knowledge_context(hits: list[RetrievalHit]) -> str:
    chunks: list[str] = []
    total_len = 0
    for index, hit in enumerate(hits, start=1):
        chunk = "\n".join([
            f"[知识 {index}]",
            f"{KEY_BIG_CODE}: {hit.item.major_code}",
            f"{KEY_BIG_TITLE}: {hit.item.major_title}",
            f"{KEY_SMALL_CODE}: {hit.item.minor_code}",
            f"{KEY_SMALL_TITLE}: {hit.item.minor_title}",
            f"得分: {hit.score:.4f}",
            f"来源: {hit.item.source}",
            "知识内容:",
            hit.item.body,
        ])
        if total_len + len(chunk) > SETTINGS.rag_context_limit and chunks:
            break
        chunks.append(chunk)
        total_len += len(chunk)
    return "\n\n".join(chunks)


def trace_hits(hits: list[RetrievalHit]) -> list[dict[str, Any]]:
    return [
        {
            "score": round(hit.score, 4),
            "majorCode": hit.item.major_code,
            "majorName": hit.item.major_title,
            "minorCode": hit.item.minor_code,
            "minorName": hit.item.minor_title,
            "source": hit.item.source,
            "bodyPreview": hit.item.body[:300],
        }
        for hit in hits
    ]


def split_title_description(text: str) -> tuple[str, str]:
    parts = re.split(r"[:：]", text, maxsplit=1)
    if len(parts) == 2:
        return parts[0].strip(), parts[1].strip()
    return text.strip(), ""


def find_service_answer(info: str, problem_item: dict[str, str]) -> str:
    segments = split_dialogue(info)
    if not segments:
        return ""

    query = retrieval_query(info, problem_item)
    query_tokens = tokenize_text(query)
    summary = problem_item.get(KEY_RAW_SUMMARY, "")
    matched_index = -1
    best_score = -1.0

    for index, segment in enumerate(segments):
        if segment["speaker"] not in {CUSTOMER_LABEL, USER_LABEL}:
            continue
        score = 0.0
        if summary and summary in segment["text"]:
            score += 10.0
        segment_tokens = tokenize_text(segment["text"])
        overlap = set(query_tokens.keys()) & set(segment_tokens.keys())
        score += float(len(overlap))
        if score > best_score:
            best_score = score
            matched_index = index

    if matched_index >= 0:
        for segment in segments[matched_index + 1:]:
            if segment["speaker"] == SERVICE_LABEL:
                return segment["text"]

    best_answer = ""
    best_answer_score = 0.0
    for segment in segments:
        if segment["speaker"] != SERVICE_LABEL:
            continue
        segment_tokens = tokenize_text(segment["text"])
        overlap = set(query_tokens.keys()) & set(segment_tokens.keys())
        score = float(len(overlap))
        if score > best_answer_score:
            best_answer_score = score
            best_answer = segment["text"]
    return best_answer


def fallback_record(problem_item: dict[str, str], answer: str) -> dict[str, str]:
    return {
        KEY_TARGET_PROBLEM: problem_item.get(KEY_PROBLEM, ""),
        KEY_MAJOR_CODE: "00",
        KEY_MAJOR_NAME: "\u65b0\u5206\u7c7b",
        KEY_MINOR_CODE: "000",
        KEY_MINOR_NAME: "\u65b0\u5206\u7c7b",
        KEY_ANSWER: answer,
        KEY_RAW_SUMMARY: problem_item.get(KEY_RAW_SUMMARY, ""),
        KEY_EXPLAIN: problem_item.get(KEY_EXPLAIN, ""),
        KEY_CONFIDENCE: LOW_CONFIDENCE,
        KEY_CONFIDENCE_REASON: NEW_CATEGORY_CONFIDENCE_REASON,
    }


def rag_record_from_hit(
    problem_item: dict[str, str],
    answer: str,
    hit: Optional[RetrievalHit],
) -> dict[str, str]:
    if hit is None or hit.score < SETTINGS.rag_min_score:
        return fallback_record(problem_item, answer)

    return {
        KEY_TARGET_PROBLEM: problem_item.get(KEY_PROBLEM, ""),
        KEY_MAJOR_CODE: hit.item.major_code,
        KEY_MAJOR_NAME: hit.item.major_title,
        KEY_MINOR_CODE: hit.item.minor_code,
        KEY_MINOR_NAME: hit.item.minor_title,
        KEY_ANSWER: answer,
        KEY_RAW_SUMMARY: problem_item.get(KEY_RAW_SUMMARY, ""),
        KEY_EXPLAIN: problem_item.get(KEY_EXPLAIN, ""),
        KEY_CONFIDENCE: LOW_CONFIDENCE,
        KEY_CONFIDENCE_REASON: RAG_ONLY_CONFIDENCE_REASON,
    }


def mock_classify_one(
    info: str,
    problem_item: dict[str, str],
) -> tuple[dict[str, str], dict[str, Any]]:
    query = retrieval_query(info, problem_item)
    hits = KNOWLEDGE_RETRIEVER.retrieve(query)
    answer = find_service_answer(info, problem_item)
    top_hit = hits[0] if hits else None
    result = rag_record_from_hit(problem_item, answer, top_hit)
    trace = {
        "problem": problem_item.get(KEY_PROBLEM, ""),
        "query": query,
        "retrieved": trace_hits(hits),
    }
    return result, trace


def mock_classify(info: str, problems: list[dict[str, str]]) -> tuple[list[dict[str, str]], list[dict[str, Any]]]:
    classified = parallel_map_ordered(
        RAG_CLASSIFICATION_EXECUTOR,
        lambda problem_item: mock_classify_one(info, problem_item),
        problems,
    )
    results = [result for result, _ in classified]
    traces = [trace for _, trace in classified]
    return finalize_classification_results(results), traces


def build_prompt(info: str, one_problem_json: str, context: str) -> str:
    return f"""
/no_think
You are a telecom objection classification assistant.
Classify the single customer problem using the retrieved knowledge.

Rules:
1. Output must be a pure JSON array.
2. Each item must contain these exact fields:
   "{KEY_TARGET_PROBLEM}", "{KEY_MAJOR_CODE}", "{KEY_MAJOR_NAME}", "{KEY_MINOR_CODE}", "{KEY_MINOR_NAME}", "{KEY_ANSWER}", "{KEY_RAW_SUMMARY}", "{KEY_EXPLAIN}", "{KEY_CONFIDENCE}", "{KEY_CONFIDENCE_REASON}".
3. "{KEY_TARGET_PROBLEM}" must stay exactly the same as the input problem.
4. Prefer the retrieved knowledge. If there is no suitable match, output "{KEY_MAJOR_CODE}" as "00" and "{KEY_MAJOR_NAME}" as "新分类".
5. "{KEY_ANSWER}" should copy the matching service response from <info>. If not found, leave it empty.
6. "{KEY_CONFIDENCE}" must be exactly "high", "medium", or "low":
   - "high": the retrieved knowledge match is clear and unique, with sufficient evidence;
   - "medium": there is supporting evidence, but similar candidates or ambiguity remain;
   - "low": evidence is insufficient, candidates conflict, or only a new classification is possible.
7. "{KEY_CONFIDENCE_REASON}" must contain one short, verifiable reason when "{KEY_CONFIDENCE}" is "low",
   such as no matching knowledge, conflicting candidates, or insufficient classification evidence.
   It must be an empty string when "{KEY_CONFIDENCE}" is "high" or "medium".
   Output only an audit-ready conclusion, never hidden reasoning or a chain of thought.
8. If "{KEY_MAJOR_CODE}" is "00" or "{KEY_MINOR_CODE}" is "000", "{KEY_CONFIDENCE}" must be "low"
   and "{KEY_CONFIDENCE_REASON}" must state that no existing classification knowledge matched.
9. Do not output "{KEY_REVIEW_STATUS}". It is added by the application after results are merged.
10. Do not output any explanation outside JSON.

<knowledge>
{context if context else "No retrieved knowledge."}
</knowledge>

<info>
{info}
</info>

<problem>
{one_problem_json}
</problem>
""".strip()


def build_java_aligned_prompt(info: str, one_problem_json: str, context: str) -> str:
    return f"""
/no_think
你是一个电信公司的客服总管。你将对一段客服与客户对话进行分析。
你的主要任务是：根据对话内容，以及已经抽取好的单个客户问题，结合 RAG 检索到的“客户异议分类”知识，
对该问题进行精确归类，并从 <info> 中找到与该问题对应的客服回答。

其中：
- 对话全文放在 <info></info> 标签中；
- 当前待分类的问题放在 <problem></problem> 标签中；
- 客户异议分类知识通过 <knowledge></knowledge> 标签注入。

<knowledge>
{context if context else "没有检索到可用的分类知识。"}
</knowledge>

<info>
{info}
</info>

<problem>
{one_problem_json}
</problem>

输出要求：
1. 输出格式必须是一个 JSON 数组，例如：
   [
     {{
       "{KEY_TARGET_PROBLEM}": "",
       "{KEY_MAJOR_CODE}": "",
       "{KEY_MAJOR_NAME}": "",
       "{KEY_MINOR_CODE}": "",
       "{KEY_MINOR_NAME}": "",
       "{KEY_ANSWER}": "",
       "{KEY_RAW_SUMMARY}": "",
       "{KEY_EXPLAIN}": "",
       "{KEY_CONFIDENCE}": "low",
       "{KEY_CONFIDENCE_REASON}": "分类依据不足或存在歧义，请人工核对分类结果。"
     }}
   ]
2. "{KEY_TARGET_PROBLEM}" 必须与输入问题保持完全一致，不允许改写。
3. 大类/小类编号和名称必须直接复制检索知识中的原文，尤其不要省略冒号后的说明。
4. 如果没有匹配项，输出 "{KEY_MAJOR_CODE}" 为 "00"、"{KEY_MAJOR_NAME}" 为 "新分类"，
   "{KEY_MINOR_CODE}" 为 "000"、"{KEY_MINOR_NAME}" 为 "新分类"。
5. "{KEY_ANSWER}" 必须尽量从 <info> 中找到并原样复制对应客服回复；找不到则输出空字符串，严禁编造。
6. "{KEY_RAW_SUMMARY}"、"{KEY_EXPLAIN}" 必须从输入问题中复制，不允许丢失。
7. "{KEY_CONFIDENCE}" 只能输出 "high"、"medium" 或 "low"：
   - "high"：知识命中明确且唯一，分类依据充分；
   - "medium"：有分类依据，但存在相近候选或一定歧义；
   - "low"：证据不足、候选冲突，或只能归入新分类。
8. 必须输出 "{KEY_CONFIDENCE_REASON}"：
   - 当 "{KEY_CONFIDENCE}" 为 "low" 时，必须用一句简短、可核验的话说明低置信度原因，例如未检索到匹配知识、存在多个相近候选或分类依据不足；
   - 当 "{KEY_CONFIDENCE}" 为 "high" 或 "medium" 时，必须输出空字符串；
   - 只输出审核所需的结论性依据，严禁输出思考过程或推理链。
9. 若 "{KEY_MAJOR_CODE}" 为 "00" 或 "{KEY_MINOR_CODE}" 为 "000"，"{KEY_CONFIDENCE}" 必须为 "low"，
   且 "{KEY_CONFIDENCE_REASON}" 必须说明未匹配到现有分类知识。
10. 不要输出 "{KEY_REVIEW_STATUS}"，该字段由程序在结果合并后统一生成。
11. 严禁输出 JSON 以外的解释、注释、Markdown 代码块、思考过程或 <think> 标签。
""".strip()


class HFClassifier:
    def __init__(self) -> None:
        self._load_lock = threading.Lock()
        self._inference_lock = threading.Lock()
        self._loaded = False
        self._load_error: Optional[str] = None
        self._tokenizer = None
        self._model = None

    @property
    def loaded(self) -> bool:
        return self._loaded

    @property
    def load_error(self) -> Optional[str]:
        return self._load_error

    def _resolve_dtype(self, torch_module):
        if SETTINGS.torch_dtype == "float16":
            return torch_module.float16
        if SETTINGS.torch_dtype == "float32":
            return torch_module.float32
        if SETTINGS.torch_dtype == "bfloat16":
            return torch_module.bfloat16
        return torch_module.float16 if torch_module.cuda.is_available() else torch_module.float32

    def ensure_loaded(self) -> None:
        if self._loaded:
            return
        with self._load_lock:
            if self._loaded:
                return
            try:
                if not SETTINGS.base_model_dir:
                    raise ValueError("BASE_MODEL_DIR is not configured")

                from transformers import AutoModelForCausalLM, AutoTokenizer
                from peft import PeftModel
                import torch

                if not torch.cuda.is_available() and not SETTINGS.hf_allow_cpu:
                    raise RuntimeError(
                        "CUDA is unavailable and HF_ALLOW_CPU is false; "
                        "refusing to load qwen3-8b on CPU"
                    )

                logger.info("Loading tokenizer from %s", SETTINGS.base_model_dir)
                tokenizer = AutoTokenizer.from_pretrained(
                    SETTINGS.base_model_dir,
                    trust_remote_code=SETTINGS.trust_remote_code,
                )
                tokenizer.padding_side = "left"
                if tokenizer.pad_token_id is None:
                    tokenizer.pad_token = tokenizer.eos_token

                model_kwargs = {
                    "torch_dtype": self._resolve_dtype(torch),
                    "trust_remote_code": SETTINGS.trust_remote_code,
                }
                if torch.cuda.is_available():
                    model_kwargs["device_map"] = "auto"

                logger.info("Loading base model from %s", SETTINGS.base_model_dir)
                base_model = AutoModelForCausalLM.from_pretrained(
                    SETTINGS.base_model_dir,
                    **model_kwargs,
                )

                logger.info("Loading adapter from %s", SETTINGS.adapter_dir)
                model = PeftModel.from_pretrained(base_model, SETTINGS.adapter_dir)
                model.eval()
                if not torch.cuda.is_available():
                    model = model.cpu()

                self._tokenizer = tokenizer
                self._model = model
                self._loaded = True
                self._load_error = None
                logger.info("HF classifier loaded successfully")
            except Exception as exc:
                self._load_error = str(exc)
                logger.exception("Failed to load HF classifier")
                raise

    def _prepare_classification(
        self,
        info: str,
        problem_item: dict[str, str],
    ) -> PreparedClassification:
        query = retrieval_query(info, problem_item)
        hits = KNOWLEDGE_RETRIEVER.retrieve(query)
        return PreparedClassification(
            problem_item=problem_item,
            hits=hits,
            query=query,
        )

    def _generate_raw_batch(
        self,
        info: str,
        prepared_batch: list[PreparedClassification],
    ) -> list[str]:
        import torch

        tokenizer = self._tokenizer
        model = self._model
        conversations: list[list[dict[str, str]]] = []
        prompts: list[str] = []

        for prepared in prepared_batch:
            one_problem_json = json.dumps(prepared.problem_item, ensure_ascii=False)
            context = knowledge_context(prepared.hits)
            prompt = build_java_aligned_prompt(info, one_problem_json, context)
            prompts.append(prompt)
            conversations.append([
                {
                    "role": "system",
                    "content": "你是问题分类助手。你只能输出合法 JSON，不能输出任何额外解释。",
                },
                {
                    "role": "user",
                    "content": prompt,
                },
            ])

        with self._inference_lock:
            if hasattr(tokenizer, "apply_chat_template"):
                inputs = tokenizer.apply_chat_template(
                    conversations,
                    tokenize=True,
                    add_generation_prompt=True,
                    padding=True,
                    return_tensors="pt",
                    return_dict=True,
                )
            else:
                inputs = tokenizer(
                    prompts,
                    padding=True,
                    return_tensors="pt",
                )

            if torch.cuda.is_available():
                inputs = {
                    key: value.to(model.device)
                    for key, value in inputs.items()
                }

            with torch.no_grad():
                outputs = model.generate(
                    **inputs,
                    max_new_tokens=SETTINGS.max_new_tokens,
                    do_sample=False,
                    pad_token_id=tokenizer.pad_token_id,
                    eos_token_id=tokenizer.eos_token_id,
                    use_cache=True,
                    temperature=None,
                    top_p=None,
                    top_k=None,
                )

            input_width = inputs["input_ids"].shape[1]
            raw_texts = [
                tokenizer.decode(
                    outputs[index][input_width:],
                    skip_special_tokens=True,
                )
                for index in range(len(prepared_batch))
            ]

        for raw_text in raw_texts:
            logger.info(
                "hf classify raw output preview=%s",
                raw_text[:1000] if raw_text else "<empty>",
            )
        return raw_texts

    def _parse_generated_result(
        self,
        raw_text: str,
        problem_item: dict[str, str],
    ) -> list[dict[str, str]]:
        sanitized = normalize_json_like_text(raw_text)
        cleaned = extract_first_json_block(clean_json_text(sanitized))
        if cleaned:
            parsed = json.loads(cleaned)
            normalized = normalize_classify_result(parsed, problem_item)
            if normalized:
                return normalized

        salvaged = salvage_classification_items(sanitized, problem_item)
        if salvaged:
            logger.warning(
                "hf classify salvaged %s items from partial output",
                len(salvaged),
            )
            return salvaged
        raise ValueError("no classification items extracted from model output")

    def _generate_batch(
        self,
        info: str,
        prepared_batch: list[PreparedClassification],
    ) -> list[tuple[list[dict[str, str]], dict[str, Any]]]:
        if not prepared_batch:
            return []
        self.ensure_loaded()

        classified: list[
            Optional[tuple[list[dict[str, str]], dict[str, Any]]]
        ] = [None] * len(prepared_batch)
        pending = list(range(len(prepared_batch)))
        last_raw_texts = [""] * len(prepared_batch)
        last_errors: list[Optional[Exception]] = [None] * len(prepared_batch)

        for attempt in range(SETTINGS.max_retries + 1):
            if not pending:
                break

            retry_batch_size = MAX_HF_BATCH_SIZE if attempt == 0 else 1
            next_pending: list[int] = []
            for start in range(0, len(pending), retry_batch_size):
                indexes = pending[start:start + retry_batch_size]
                retry_batch = [prepared_batch[index] for index in indexes]
                try:
                    raw_texts = self._generate_raw_batch(info, retry_batch)
                    if len(raw_texts) != len(indexes):
                        raise ValueError(
                            "model batch output count does not match input count"
                        )
                except Exception as exc:
                    logger.warning(
                        "hf batch generation failed on attempt %s/%s: %s",
                        attempt + 1,
                        SETTINGS.max_retries + 1,
                        exc,
                    )
                    for index in indexes:
                        last_errors[index] = exc
                        next_pending.append(index)
                    continue

                for index, raw_text in zip(indexes, raw_texts):
                    last_raw_texts[index] = raw_text
                    prepared = prepared_batch[index]
                    try:
                        one_result = self._parse_generated_result(
                            raw_text,
                            prepared.problem_item,
                        )
                        classified[index] = (
                            one_result,
                            {
                                "raw": raw_text,
                                "retrieved": trace_hits(prepared.hits),
                                "problem": prepared.problem_item.get(KEY_PROBLEM, ""),
                                "query": prepared.query,
                            },
                        )
                    except Exception as exc:
                        last_errors[index] = exc
                        next_pending.append(index)
                        logger.warning(
                            "hf classify parse failed on attempt %s/%s: %s",
                            attempt + 1,
                            SETTINGS.max_retries + 1,
                            exc,
                        )
            pending = next_pending

        for index in pending:
            prepared = prepared_batch[index]
            logger.warning(
                "hf classify falling back to retrieved knowledge: %s",
                last_errors[index],
            )
            fallback = rag_record_from_hit(
                prepared.problem_item,
                find_service_answer(info, prepared.problem_item),
                prepared.hits[0] if prepared.hits else None,
            )
            classified[index] = (
                [fallback],
                {
                    "raw": last_raw_texts[index],
                    "retrieved": trace_hits(prepared.hits),
                    "fallback": True,
                    "problem": prepared.problem_item.get(KEY_PROBLEM, ""),
                    "query": prepared.query,
                },
            )

        return [
            result
            for result in classified
            if result is not None
        ]

    def _generate_one(
        self,
        info: str,
        problem_item: dict[str, str],
        hits: list[RetrievalHit],
    ) -> tuple[list[dict[str, str]], dict[str, Any]]:
        prepared = PreparedClassification(
            problem_item=problem_item,
            hits=hits,
            query=retrieval_query(info, problem_item),
        )
        return self._generate_batch(info, [prepared])[0]

    def classify(
        self,
        info: str,
        problems: list[dict[str, str]],
    ) -> tuple[list[dict[str, str]], list[dict[str, Any]]]:
        prepared = parallel_map_ordered(
            RAG_CLASSIFICATION_EXECUTOR,
            lambda problem_item: self._prepare_classification(info, problem_item),
            problems,
        )
        classified: list[
            tuple[list[dict[str, str]], dict[str, Any]]
        ] = []
        for start in range(0, len(prepared), MAX_HF_BATCH_SIZE):
            classified.extend(
                self._generate_batch(
                    info,
                    prepared[start:start + MAX_HF_BATCH_SIZE],
                )
            )

        all_results: list[dict[str, str]] = []
        traces: list[dict[str, Any]] = []
        for one_result, trace in classified:
            all_results.extend(one_result)
            traces.append(trace)
        return finalize_classification_results(all_results), traces


HF_CLASSIFIER = HFClassifier()


@app.get("/health")
def health() -> dict[str, Any]:
    try:
        KNOWLEDGE_RETRIEVER.ensure_loaded()
    except Exception:
        pass

    runtime = hf_execution_state()

    payload = {
        "status": "ok",
        "mode": SETTINGS.mode,
        "effectiveMode": runtime["effectiveMode"],
        "warning": runtime["warning"],
        "baseModelDir": SETTINGS.base_model_dir,
        "baseModelExists": bool(SETTINGS.base_model_dir and Path(SETTINGS.base_model_dir).exists()),
        "adapterDir": SETTINGS.adapter_dir,
        "adapterExists": bool(SETTINGS.adapter_dir and Path(SETTINGS.adapter_dir).exists()),
        "hfAllowCpu": SETTINGS.hf_allow_cpu,
        "torchAvailable": runtime["torchAvailable"],
        "cudaAvailable": runtime["cudaAvailable"],
        "deviceName": runtime["deviceName"],
        "torchError": runtime["error"],
        "loaded": HF_CLASSIFIER.loaded,
        "loadError": HF_CLASSIFIER.load_error,
        "knowledgeDir": KNOWLEDGE_RETRIEVER.knowledge_dir,
        "knowledgeLoaded": KNOWLEDGE_RETRIEVER.loaded,
        "knowledgeLoadError": KNOWLEDGE_RETRIEVER.load_error,
        "knowledgeCount": KNOWLEDGE_RETRIEVER.item_count,
        "ragCache": KNOWLEDGE_RETRIEVER.cache_snapshot,
        "ragTopK": SETTINGS.rag_top_k,
        "ragMinScore": SETTINGS.rag_min_score,
    }
    return json_utf8_response(payload)


@app.get("/metrics")
def metrics() -> JSONResponse:
    return json_utf8_response(
        {
            "code": 0,
            "message": "ok",
            "data": {
                "service": SERVICE_METRICS.snapshot(),
                "ragCache": KNOWLEDGE_RETRIEVER.cache_snapshot,
            },
        }
    )


@app.post("/classify")
async def classify(
    request: Request,
    req: Optional[ClassifyRequest] = None,
) -> dict[str, Any]:
    start = time.time()
    try:
        await run_blocking_classification(KNOWLEDGE_RETRIEVER.ensure_loaded)

        raw_text = ""
        info = ""
        problem_text = ""
        problems_payload: Any = None

        if req is not None:
            info = req.info or ""
            problem_text = str(req.problem or "").strip()
            problems_payload = req.problems
        else:
            raw_bytes = await request.body()
            raw_text = raw_bytes.decode("utf-8", errors="ignore").strip()
            if raw_text:
                try:
                    payload = json.loads(raw_text)
                    if isinstance(payload, dict):
                        info = str(payload.get("info", "")).strip()
                        problem_text = str(payload.get("problem", "")).strip()
                        problems_payload = payload.get("problems")
                    elif isinstance(payload, str):
                        info = payload.strip()
                except Exception:
                    info = raw_text

        normalized_problem_text, problems = normalize_problem_input(problem_text, problems_payload)

        logger.info("classify request raw body: %s", raw_text if raw_text else "<empty>")
        logger.info(
            "classify request parsed info length=%s preview=%s",
            len(info),
            info[:120] if info else "<empty>",
        )
        logger.info("classify request problem preview=%s", normalized_problem_text[:500] if normalized_problem_text else "<empty>")
        logger.info("classify request problem count=%s", len(problems))

        if SETTINGS.mode == "mock":
            data, traces = await run_blocking_classification(
                mock_classify,
                info,
                problems,
            )
            response = {
                "code": 0,
                "message": "ok",
                "data": data,
                "model": "local-rag-mock-classifier",
                "effectiveMode": "mock",
                "latencyMs": int((time.time() - start) * 1000),
            }
            if SETTINGS.return_raw:
                response["raw"] = traces
            SERVICE_METRICS.record_node(
                "classify_request",
                status="success",
                duration_ms=(time.time() - start) * 1000,
            )
            return json_utf8_response(response)

        if SETTINGS.mode != "hf":
            return json_utf8_response({
                "code": 1,
                "message": f"unsupported CLASSIFIER_MODE: {SETTINGS.mode}",
                "data": [],
                "model": SETTINGS.mode,
                "effectiveMode": SETTINGS.mode,
                "latencyMs": int((time.time() - start) * 1000),
            })

        runtime = await run_blocking_classification(hf_execution_state)
        if runtime["effectiveMode"] == "rag-fallback":
            logger.warning("hf mode fallback activated: %s", runtime["warning"])
            data, traces = await run_blocking_classification(
                mock_classify,
                info,
                problems,
            )
            response = {
                "code": 0,
                "message": runtime["warning"] or "ok",
                "data": data,
                "model": "local-rag-cpu-fallback-classifier",
                "effectiveMode": runtime["effectiveMode"],
                "latencyMs": int((time.time() - start) * 1000),
            }
            if SETTINGS.return_raw:
                response["raw"] = traces
            SERVICE_METRICS.record_node(
                "classify_request",
                status="success",
                duration_ms=(time.time() - start) * 1000,
            )
            return json_utf8_response(response)

        data, traces = await run_blocking_classification(
            HF_CLASSIFIER.classify,
            info,
            problems,
        )
        response = {
            "code": 0,
            "message": "ok",
            "data": data,
            "model": "qwen3-8b-lora-rag-classification",
            "effectiveMode": runtime["effectiveMode"],
            "latencyMs": int((time.time() - start) * 1000),
        }
        if SETTINGS.return_raw:
            response["raw"] = traces
        SERVICE_METRICS.record_node(
            "classify_request",
            status="success",
            duration_ms=(time.time() - start) * 1000,
        )
        return json_utf8_response(response)
    except ClassificationOverloadedError:
        logger.warning("Classification request rejected because capacity is exhausted")
        SERVICE_METRICS.record_node(
            "classify_request",
            status="failure",
            duration_ms=(time.time() - start) * 1000,
        )
        SERVICE_METRICS.increment("classify.overloaded")
        return json_utf8_response(
            {
                "code": 1,
                "message": "classification_overloaded",
                "data": [],
                "model": SETTINGS.mode,
                "effectiveMode": SETTINGS.mode,
                "latencyMs": int((time.time() - start) * 1000),
            },
            status_code=503,
            headers={"Retry-After": "1"},
        )
    except ClassificationExecutionTimeoutError:
        logger.warning("Classification request exceeded its execution deadline")
        SERVICE_METRICS.record_node(
            "classify_request",
            status="timeout",
            duration_ms=(time.time() - start) * 1000,
        )
        return json_utf8_response(
            {
                "code": 1,
                "message": "classification_timeout",
                "data": [],
                "model": SETTINGS.mode,
                "effectiveMode": SETTINGS.mode,
                "latencyMs": int((time.time() - start) * 1000),
            },
            status_code=504,
        )
    except Exception:
        logger.exception("Classification failed")
        SERVICE_METRICS.record_node(
            "classify_request",
            status="failure",
            duration_ms=(time.time() - start) * 1000,
        )
        return json_utf8_response({
            "code": 1,
            "message": "classify_failed",
            "data": [],
            "model": SETTINGS.mode,
            "effectiveMode": SETTINGS.mode,
            "latencyMs": int((time.time() - start) * 1000),
        })


if __name__ == "__main__":
    uvicorn.run(app, host=SETTINGS.host, port=SETTINGS.port)
