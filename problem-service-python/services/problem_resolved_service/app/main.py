# -*- coding: utf-8 -*-

import asyncio
import json
import logging
import os
import re
import threading
import time
from pathlib import Path
from typing import Any

import uvicorn
from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel
from services.common.async_timeout import run_blocking_with_timeout
from services.common.metrics import MetricsRegistry
from services.common.resolution_rules import match_resolution_rule


logging.basicConfig(
    level=getattr(logging, os.getenv("LOG_LEVEL", "INFO").upper(), logging.INFO),
    format="%(asctime)s %(levelname)s %(name)s - %(message)s",
)
logger = logging.getLogger("problem-resolved-service")
SERVICE_METRICS = MetricsRegistry("problem_resolved_service")


KEY_TARGET_PROBLEM = "\u9488\u5bf9\u7684\u95ee\u9898"
KEY_MAJOR_CODE = "\u95ee\u9898\u5927\u7c7b\u7f16\u53f7"
KEY_MAJOR_NAME = "\u95ee\u9898\u5927\u7c7b\u540d\u79f0"
KEY_MINOR_CODE = "\u95ee\u9898\u5c0f\u7c7b\u7f16\u53f7"
KEY_MINOR_NAME = "\u95ee\u9898\u5c0f\u7c7b\u540d\u79f0"
KEY_ANSWER = "\u5ba2\u670d\u56de\u7b54"
KEY_VALID = "\u5224\u65ad\u56de\u7b54\u662f\u5426\u6709\u6548"
KEY_VALID_REASON = "\u5224\u65ad\u539f\u56e0"
KEY_RESOLVED = "\u5224\u65ad\u662f\u5426\u89e3\u51b3\u95ee\u9898"
KEY_RESOLVED_REASON = "\u89e3\u51b3\u95ee\u9898\u7684\u5224\u65ad\u539f\u56e0"
KEY_RAW_SUMMARY = "\u539f\u6587\u6458\u8981"
KEY_EXPLAIN = "\u89e3\u91ca"
YES = "\u662f"
NO = "\u5426"

GENERIC_PHRASES = [
    "\u8bf7\u7a0d\u540e",
    "\u8bf7\u7a0d\u7b49",
    "\u62b1\u6b49",
    "\u611f\u8c22",
    "\u5efa\u8bae",
    "\u53cd\u9988",
    "\u8f6c\u4ea4",
    "\u8054\u7cfb\u4eba\u5de5",
    "\u8054\u7cfb\u5ba2\u670d",
]

RESOLUTION_SIGNALS = [
    "\u5df2\u89e3\u51b3",
    "\u5df2\u7ecf\u89e3\u51b3",
    "\u53ef\u4ee5\u6b63\u5e38",
    "\u5df2\u6062\u590d",
    "\u5904\u7406\u5b8c\u6210",
    "\u64cd\u4f5c\u6210\u529f",
    "\u5df2\u4fee\u590d",
    "\u91cd\u65b0\u5c1d\u8bd5",
    "\u91cd\u65b0\u767b\u5f55",
]

UNRESOLVED_SIGNALS = [
    "\u65e0\u6cd5",
    "\u4e0d\u80fd",
    "\u4e0d\u652f\u6301",
    "\u9700\u8981\u7b49\u5f85",
    "\u9700\u8981\u6838\u5b9e",
    "\u8fdb\u4e00\u6b65\u6838\u5b9e",
    "\u8f6c\u4ea4",
    "\u5347\u7ea7",
    "\u6ca1\u6709\u6743\u9650",
    "\u6682\u65f6",
]


class ResolveRequest(BaseModel):
    info: str = ""
    items: Any | None = None
    validAnswers: Any | None = None
    validAnswersJson: Any | None = None
    data: Any | None = None
    results: Any | None = None


def env_bool(name: str, default: bool) -> bool:
    value = os.getenv(name)
    if value is None:
        return default
    return value.strip().lower() in {"1", "true", "yes", "on"}


def resolve_adapter_dir(path_text: str) -> str:
    candidate = Path(path_text)
    if not candidate.exists():
        return path_text
    if candidate.is_file():
        return str(candidate)
    if (candidate / "adapter_model.safetensors").exists():
        return str(candidate)

    for subdir in candidate.iterdir():
        if subdir.is_dir() and (subdir / "adapter_model.safetensors").exists():
            return str(subdir)
    return str(candidate)


def default_adapter_dir() -> str:
    candidates = [
        r"E:\hangdong_tool\model\resolved",
        r"E:\hangdong_tool\model\resolution",
        r"E:\hangdong_tool\model\problem_resolved",
    ]
    for candidate in candidates:
        resolved = resolve_adapter_dir(candidate)
        if Path(resolved).exists():
            return resolved
    return resolve_adapter_dir(candidates[0])


class Settings:
    mode = os.getenv("RESOLVER_MODE", "mock").strip().lower()
    host = os.getenv("HOST", "127.0.0.1")
    port = int(os.getenv("PORT", "9004"))
    base_model_dir = os.getenv("BASE_MODEL_DIR", "").strip()
    adapter_dir = resolve_adapter_dir(os.getenv("ADAPTER_DIR", default_adapter_dir()).strip())
    max_new_tokens = int(os.getenv("MAX_NEW_TOKENS", "256"))
    temperature = float(os.getenv("TEMPERATURE", "0.0"))
    top_p = float(os.getenv("TOP_P", "1.0"))
    trust_remote_code = env_bool("TRUST_REMOTE_CODE", True)
    return_raw = env_bool("RETURN_RAW", False)
    torch_dtype = os.getenv("TORCH_DTYPE", "auto").strip().lower()
    max_retries = int(os.getenv("MAX_RETRIES", "1"))
    hf_allow_cpu = env_bool("HF_ALLOW_CPU", False)
    execution_timeout_seconds = float(os.getenv("RESOLVE_EXECUTION_TIMEOUT_SECONDS", "110"))


SETTINGS = Settings()
app = FastAPI(title="Problem Resolved Service", version="1.0.0")


def json_utf8_response(payload: dict[str, Any]) -> JSONResponse:
    return JSONResponse(
        content=payload,
        media_type="application/json",
        headers={"Content-Type": "application/json; charset=utf-8"},
    )


def apply_front_rules(
    items: list[dict[str, Any]],
) -> tuple[list[dict[str, Any] | None], list[tuple[int, dict[str, Any]]]]:
    resolved_items: list[dict[str, Any] | None] = []
    remaining_items: list[tuple[int, dict[str, Any]]] = []

    for index, item in enumerate(items):
        match = match_resolution_rule(item.get(KEY_ANSWER, ""))
        if match is None:
            resolved_items.append(None)
            remaining_items.append((index, item))
            continue
        SERVICE_METRICS.increment("rules.hit")
        SERVICE_METRICS.increment("rules.avoidedModelCalls")
        logger.info(
            "resolution front rule matched rule=%s phrase=%s problem=%s",
            match.name,
            match.phrase,
            item.get(KEY_TARGET_PROBLEM, ""),
        )
        resolved_items.append(build_resolve_record(item, NO, match.reason))

    return resolved_items, remaining_items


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
            effective_mode = "mock-fallback"
            warning = "torch is unavailable, falling back to heuristic resolution"
        elif not runtime["cudaAvailable"] and not SETTINGS.hf_allow_cpu:
            effective_mode = "mock-fallback"
            warning = "CUDA is unavailable, falling back to heuristic resolution"
        elif not runtime["cudaAvailable"] and SETTINGS.hf_allow_cpu:
            effective_mode = "hf-cpu"
            warning = "CUDA is unavailable, hf resolver will run on CPU and may be very slow"

    return {
        "effectiveMode": effective_mode,
        "warning": warning,
        **runtime,
    }


def clean_result(raw: str | None) -> str | None:
    if raw is None:
        return None
    text = raw.strip()
    if not text:
        return None
    if text.startswith("```"):
        first_break = text.find("\n")
        if first_break > 0:
            text = text[first_break + 1 :]
        if text.endswith("```"):
            text = text[:-3]
        text = text.strip()
    if "<" in text and ">" in text:
        text = re.sub(r"<[^>]+>", "", text).strip()
    return text or None


def extract_first_json_block(text: str) -> str:
    if not text:
        return ""

    start = -1
    stack: list[str] = []
    in_string = False
    escaped = False

    for index, ch in enumerate(text):
        if start < 0 and ch in "[{":
            start = index
            stack.append("]" if ch == "[" else "}")
            continue
        if start < 0:
            continue

        if in_string:
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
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
            if stack and ch == stack[-1]:
                stack.pop()
                if not stack:
                    return text[start : index + 1]

    return text[start:] if start >= 0 else text


def normalize_json_like_text(text: str) -> str:
    normalized = text.strip()
    normalized = re.sub(r"^```json\s*", "", normalized, flags=re.IGNORECASE)
    normalized = re.sub(r"^```\s*", "", normalized)
    normalized = re.sub(r"\s*```$", "", normalized)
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


def parse_candidate(candidate: Any) -> list[dict[str, Any]]:
    if candidate is None:
        return []
    if isinstance(candidate, list):
        return [item for item in candidate if isinstance(item, dict)]
    if isinstance(candidate, dict):
        for key in ("data", "result", "results", "items"):
            value = candidate.get(key)
            parsed = parse_candidate(value)
            if parsed:
                return parsed
        return [candidate]
    if isinstance(candidate, str):
        cleaned = clean_result(candidate)
        if not cleaned:
            return []
        json_text = extract_first_json_block(normalize_json_like_text(cleaned))
        try:
            return parse_candidate(json.loads(json_text))
        except Exception:
            return []
    return []


def first_non_blank(*values: Any) -> str:
    for value in values:
        if value is None:
            continue
        text = str(value).strip()
        if text:
            return text
    return ""


def normalize_yes_no(value: Any, default: str = "") -> str:
    text = first_non_blank(value).lower()
    if not text:
        return default
    if text in {"yes", "y", "true", "1", YES.lower()}:
        return YES
    if text in {"no", "n", "false", "0", NO.lower()}:
        return NO
    if "\u662f" in text:
        return YES
    if "\u5426" in text:
        return NO
    return default


def normalize_valid_item(item: dict[str, Any], info: str) -> dict[str, Any]:
    normalized: dict[str, Any] = {
        KEY_TARGET_PROBLEM: first_non_blank(item.get(KEY_TARGET_PROBLEM), item.get("problem")),
        KEY_MAJOR_CODE: first_non_blank(item.get(KEY_MAJOR_CODE), item.get("majorCode")),
        KEY_MAJOR_NAME: first_non_blank(item.get(KEY_MAJOR_NAME), item.get("majorName")),
        KEY_MINOR_CODE: first_non_blank(item.get(KEY_MINOR_CODE), item.get("minorCode")),
        KEY_MINOR_NAME: first_non_blank(item.get(KEY_MINOR_NAME), item.get("minorName")),
        KEY_ANSWER: first_non_blank(item.get(KEY_ANSWER), item.get("answer")),
        KEY_VALID: normalize_yes_no(item.get(KEY_VALID), YES),
        KEY_VALID_REASON: first_non_blank(item.get(KEY_VALID_REASON), item.get("validReason")),
        KEY_RESOLVED: normalize_yes_no(item.get(KEY_RESOLVED), ""),
        KEY_RESOLVED_REASON: first_non_blank(item.get(KEY_RESOLVED_REASON), item.get("resolvedReason")),
        KEY_RAW_SUMMARY: first_non_blank(item.get(KEY_RAW_SUMMARY), item.get("summary"), info[:200]),
        KEY_EXPLAIN: first_non_blank(item.get(KEY_EXPLAIN), item.get("explain")),
    }
    if not normalized[KEY_EXPLAIN]:
        normalized[KEY_EXPLAIN] = normalized[KEY_TARGET_PROBLEM] or normalized[KEY_RAW_SUMMARY]
    return normalized


def pick_valid_items(payload: ResolveRequest) -> list[dict[str, Any]]:
    candidates = [
        payload.items,
        payload.validAnswers,
        payload.data,
        payload.results,
        payload.validAnswersJson,
    ]
    for candidate in candidates:
        parsed = parse_candidate(candidate)
        if parsed:
            return [normalize_valid_item(item, payload.info) for item in parsed]
    return []


def tokenize_text(text: str) -> list[str]:
    if not text:
        return []
    return [token.lower() for token in re.findall(r"[A-Za-z0-9_\u4e00-\u9fff]+", text)]


def answer_is_low_information(answer: str) -> bool:
    compact = re.sub(r"\s+", "", answer)
    if len(compact) < 8:
        return True
    return any(phrase in answer for phrase in GENERIC_PHRASES) and len(compact) < 40


def contains_resolution_signal(answer: str) -> bool:
    return any(signal in answer for signal in RESOLUTION_SIGNALS)


def contains_unresolved_signal(answer: str) -> bool:
    return any(signal in answer for signal in UNRESOLVED_SIGNALS)


def overlap_ratio(problem: str, answer: str) -> float:
    problem_tokens = set(tokenize_text(problem))
    if not problem_tokens:
        return 0.0
    answer_tokens = set(tokenize_text(answer))
    if not answer_tokens:
        return 0.0
    overlap = problem_tokens & answer_tokens
    return len(overlap) / max(1, len(problem_tokens))


def build_resolve_record(item: dict[str, Any], resolved: str, reason: str) -> dict[str, Any]:
    return {
        KEY_TARGET_PROBLEM: item.get(KEY_TARGET_PROBLEM, ""),
        KEY_MAJOR_CODE: item.get(KEY_MAJOR_CODE, ""),
        KEY_MAJOR_NAME: item.get(KEY_MAJOR_NAME, ""),
        KEY_MINOR_CODE: item.get(KEY_MINOR_CODE, ""),
        KEY_MINOR_NAME: item.get(KEY_MINOR_NAME, ""),
        KEY_ANSWER: item.get(KEY_ANSWER, ""),
        KEY_VALID: normalize_yes_no(item.get(KEY_VALID), YES),
        KEY_VALID_REASON: item.get(KEY_VALID_REASON, ""),
        KEY_RESOLVED: resolved,
        KEY_RESOLVED_REASON: reason,
        KEY_RAW_SUMMARY: item.get(KEY_RAW_SUMMARY, ""),
        KEY_EXPLAIN: item.get(KEY_EXPLAIN, ""),
    }


def build_default_unresolved_item(info: str) -> dict[str, Any]:
    reason = "\u6ca1\u6709\u53ef\u4f9b\u5224\u65ad\u7684\u6709\u6548\u5ba2\u670d\u56de\u7b54"
    return {
        KEY_TARGET_PROBLEM: "",
        KEY_MAJOR_CODE: "",
        KEY_MAJOR_NAME: "",
        KEY_MINOR_CODE: "",
        KEY_MINOR_NAME: "",
        KEY_ANSWER: "",
        KEY_VALID: YES,
        KEY_VALID_REASON: "",
        KEY_RESOLVED: NO,
        KEY_RESOLVED_REASON: reason,
        KEY_RAW_SUMMARY: info[:200] if info else "",
        KEY_EXPLAIN: reason,
    }


def mock_resolve_one(item: dict[str, Any]) -> dict[str, Any]:
    problem = first_non_blank(item.get(KEY_TARGET_PROBLEM), item.get(KEY_EXPLAIN))
    answer = item.get(KEY_ANSWER, "")

    if not answer.strip():
        reason = "\u7f3a\u5c11\u5ba2\u670d\u56de\u7b54\u5185\u5bb9\uff0c\u65e0\u6cd5\u5224\u65ad\u95ee\u9898\u662f\u5426\u5df2\u89e3\u51b3"
        return build_resolve_record(item, NO, reason)

    if answer_is_low_information(answer):
        reason = "\u56de\u7b54\u5185\u5bb9\u504f\u7b3c\u7edf\uff0c\u66f4\u50cf\u5f15\u5bfc\u6216\u5ba2\u5957\u8bdd\uff0c\u4e0d\u8db3\u4ee5\u5224\u5b9a\u5df2\u89e3\u51b3\u95ee\u9898"
        return build_resolve_record(item, NO, reason)

    if contains_unresolved_signal(answer):
        reason = "\u56de\u7b54\u4e2d\u4ecd\u5305\u542b\u65e0\u6cd5\u5904\u7406\uff0c\u9700\u7b49\u5f85\u6216\u9700\u8fdb\u4e00\u6b65\u8f6c\u4ea4\u7b49\u4fe1\u53f7"
        if contains_resolution_signal(answer) and overlap_ratio(problem, answer) >= 0.6:
            reason = "\u56de\u7b54\u867d\u7136\u5305\u542b\u98ce\u9669\u8bcd\uff0c\u4f46\u7ed9\u51fa\u4e86\u76f4\u63a5\u53ef\u6267\u884c\u7684\u5904\u7406\u65b9\u6848\u4e14\u4e0e\u95ee\u9898\u4e3b\u9898\u4e00\u81f4"
            return build_resolve_record(item, YES, reason)
        return build_resolve_record(item, NO, reason)

    if contains_resolution_signal(answer):
        reason = "\u56de\u7b54\u7ed9\u51fa\u4e86\u76f4\u63a5\u5904\u7406\u7ed3\u679c\u6216\u53ef\u6267\u884c\u65b9\u6848\uff0c\u4e14\u4e0e\u95ee\u9898\u4e3b\u9898\u4fdd\u6301\u4e00\u81f4"
        return build_resolve_record(item, YES, reason)

    ratio = overlap_ratio(problem, answer)
    if ratio >= 0.6:
        reason = "\u56de\u7b54\u4e0e\u95ee\u9898\u5173\u952e\u8bcd\u5339\u914d\u5ea6\u8f83\u9ad8\uff0c\u4e14\u6ca1\u6709\u660e\u663e\u7684\u672a\u89e3\u51b3\u4fe1\u53f7"
        return build_resolve_record(item, YES, reason)

    reason = "\u5c3d\u7ba1\u56de\u7b54\u88ab\u5224\u5b9a\u4e3a\u6709\u6548\uff0c\u4f46\u7f3a\u5c11\u8db3\u591f\u8bc1\u636e\u8bc1\u660e\u95ee\u9898\u5df2\u88ab\u89e3\u51b3"
    return build_resolve_record(item, NO, reason)


def mock_resolve(items: list[dict[str, Any]]) -> list[dict[str, Any]]:
    return [mock_resolve_one(item) for item in items]


def build_prompt(info: str, items: list[dict[str, Any]]) -> str:
    schema = [
        KEY_TARGET_PROBLEM,
        KEY_MAJOR_CODE,
        KEY_MAJOR_NAME,
        KEY_MINOR_CODE,
        KEY_MINOR_NAME,
        KEY_ANSWER,
        KEY_VALID,
        KEY_VALID_REASON,
        KEY_RESOLVED,
        KEY_RESOLVED_REASON,
        KEY_RAW_SUMMARY,
        KEY_EXPLAIN,
    ]
    return (
        "You are a customer-service QA evaluator.\n"
        "Task: determine whether each valid answer has actually solved the user's problem.\n"
        "Rules:\n"
        "1. Output JSON array only.\n"
        "2. Keep the original fields and add/overwrite resolved fields.\n"
        "3. Use Chinese values '\u662f' or '\u5426' for the resolved flag.\n"
        "4. If the answer is only apology, transfer, waiting, or generic guidance, mark '\u5426'.\n"
        "5. Explain the judgment briefly in Chinese.\n"
        f"Schema fields: {schema}\n"
        f"Conversation:\n{info}\n"
        f"Items:\n{json.dumps(items, ensure_ascii=False, indent=2)}\n"
    )


class HFResolver:
    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._tokenizer = None
        self._model = None
        self._error = ""

    def ensure_loaded(self) -> None:
        if self._model is not None and self._tokenizer is not None:
            return
        with self._lock:
            if self._model is not None and self._tokenizer is not None:
                return

            try:
                import torch
                from peft import PeftModel
                from transformers import AutoModelForCausalLM, AutoTokenizer
            except Exception as exc:
                self._error = f"import error: {exc}"
                raise

            dtype_map = {
                "auto": "auto",
                "float16": torch.float16,
                "bfloat16": torch.bfloat16,
                "float32": torch.float32,
            }
            torch_dtype = dtype_map.get(SETTINGS.torch_dtype, "auto")

            tokenizer_dir = SETTINGS.base_model_dir or SETTINGS.adapter_dir
            tokenizer = AutoTokenizer.from_pretrained(
                tokenizer_dir,
                trust_remote_code=SETTINGS.trust_remote_code,
            )

            base_dir = SETTINGS.base_model_dir or SETTINGS.adapter_dir
            model = AutoModelForCausalLM.from_pretrained(
                base_dir,
                torch_dtype=torch_dtype,
                trust_remote_code=SETTINGS.trust_remote_code,
                device_map="auto",
            )

            if SETTINGS.base_model_dir and SETTINGS.adapter_dir:
                model = PeftModel.from_pretrained(model, SETTINGS.adapter_dir)

            self._tokenizer = tokenizer
            self._model = model.eval()

    def predict(self, info: str, items: list[dict[str, Any]]) -> tuple[list[dict[str, Any]], str]:
        self.ensure_loaded()
        prompt = build_prompt(info, items)
        tokenizer = self._tokenizer
        model = self._model
        if tokenizer is None or model is None:
            raise RuntimeError("hf resolver not initialized")

        inputs = tokenizer(prompt, return_tensors="pt")
        try:
            model_device = next(model.parameters()).device
            inputs = {key: value.to(model_device) for key, value in inputs.items()}
        except Exception:
            pass

        outputs = model.generate(
            **inputs,
            max_new_tokens=SETTINGS.max_new_tokens,
            temperature=SETTINGS.temperature,
            top_p=SETTINGS.top_p,
            do_sample=SETTINGS.temperature > 0,
        )
        text = tokenizer.decode(outputs[0], skip_special_tokens=True)
        generated = text[len(prompt) :] if text.startswith(prompt) else text
        return normalize_hf_result(generated, items), generated


def normalize_hf_result(raw_text: str, source_items: list[dict[str, Any]]) -> list[dict[str, Any]]:
    cleaned = clean_result(raw_text) or raw_text
    json_text = extract_first_json_block(normalize_json_like_text(cleaned))
    try:
        payload = json.loads(json_text)
        parsed = parse_candidate(payload)
    except Exception:
        parsed = []

    if not parsed:
        return mock_resolve(source_items)

    results: list[dict[str, Any]] = []
    for index, source in enumerate(source_items):
        candidate = parsed[index] if index < len(parsed) else {}
        merged = dict(source)
        if isinstance(candidate, dict):
            merged.update(candidate)
        normalized = normalize_valid_item(merged, "")
        normalized[KEY_RESOLVED] = normalize_yes_no(candidate.get(KEY_RESOLVED), NO)
        normalized[KEY_RESOLVED_REASON] = first_non_blank(
            candidate.get(KEY_RESOLVED_REASON),
            candidate.get("resolvedReason"),
            normalized.get(KEY_RESOLVED_REASON),
        )
        if not normalized[KEY_RESOLVED_REASON]:
            normalized[KEY_RESOLVED_REASON] = "\u6a21\u578b\u672a\u7ed9\u51fa\u5145\u5206\u5224\u65ad\u539f\u56e0\uff0c\u5df2\u56de\u9000\u5230\u4fdd\u5b88\u7ed3\u679c"
        results.append(normalized)
    return results


HF_RESOLVER = HFResolver()


@app.get("/health")
def health() -> JSONResponse:
    state = hf_execution_state()
    return json_utf8_response(
        {
            "code": 0,
            "message": "ok",
            "service": "problem_resolved_service",
            "mode": SETTINGS.mode,
            "effectiveMode": state["effectiveMode"],
            "warning": state["warning"],
            "baseModelDir": SETTINGS.base_model_dir,
            "adapterDir": SETTINGS.adapter_dir,
            "runtime": {
                "torchAvailable": state["torchAvailable"],
                "cudaAvailable": state["cudaAvailable"],
                "deviceName": state["deviceName"],
                "error": state["error"],
            },
            "frontRules": {
                "enabled": True,
                "ruleGroups": 3,
            },
            "executionTimeoutSeconds": SETTINGS.execution_timeout_seconds,
        }
    )


@app.get("/metrics")
def metrics() -> JSONResponse:
    return json_utf8_response(
        {
            "code": 0,
            "message": "ok",
            "data": SERVICE_METRICS.snapshot(),
        }
    )


@app.post("/resolve")
async def resolve_problem(payload: ResolveRequest) -> JSONResponse:
    started_at = time.time()
    state = hf_execution_state()
    items = pick_valid_items(payload)

    if not items:
        latency_ms = int((time.time() - started_at) * 1000)
        SERVICE_METRICS.increment("resolve.emptyPayload")
        SERVICE_METRICS.record_node(
            "resolve_request",
            status="success",
            duration_ms=(time.time() - started_at) * 1000,
        )
        return json_utf8_response(
            {
                "code": 0,
                "message": "valid answers is empty",
                "data": [build_default_unresolved_item(payload.info)],
                "model": "mock-problem-resolver",
                "mode": SETTINGS.mode,
                "effectiveMode": state["effectiveMode"],
                "warning": state["warning"],
                "latencyMs": latency_ms,
            }
        )

    ordered_results, remaining_items = apply_front_rules(items)

    model_name = "mock-problem-resolver"
    raw_output = ""

    try:
        if remaining_items:
            remaining_only = [item for _, item in remaining_items]
            if SETTINGS.mode == "hf" and state["effectiveMode"] in {"hf", "hf-cpu"}:
                hf_started_at = time.time()
                try:
                    model_results, raw_output = await run_blocking_with_timeout(
                        lambda: HF_RESOLVER.predict(payload.info, remaining_only),
                        timeout_seconds=SETTINGS.execution_timeout_seconds,
                    )
                    SERVICE_METRICS.record_node(
                        "resolve_hf_inference",
                        status="success",
                        duration_ms=(time.time() - hf_started_at) * 1000,
                    )
                    model_name = "qwen3-8b-lora-problem-resolved"
                except asyncio.TimeoutError:
                    SERVICE_METRICS.record_node(
                        "resolve_hf_inference",
                        status="timeout",
                        duration_ms=(time.time() - hf_started_at) * 1000,
                    )
                    SERVICE_METRICS.increment("resolve.timeoutFallback")
                    logger.warning(
                        "resolve hf execution timed out after %.3fs, fallback to mock resolver",
                        SETTINGS.execution_timeout_seconds,
                    )
                    model_results = mock_resolve(remaining_only)
                    raw_output = ""
                    model_name = "mock-problem-resolver-timeout-fallback"
            else:
                model_results = mock_resolve(remaining_only)
            for (index, _item), result in zip(remaining_items, model_results):
                ordered_results[index] = result
    except Exception as exc:
        logger.warning("hf resolver failed, fallback to mock resolver: %s", exc)
        SERVICE_METRICS.increment("resolve.fallback")
        model_results = mock_resolve([item for _, item in remaining_items])
        for (index, _item), result in zip(remaining_items, model_results):
            ordered_results[index] = result
        raw_output = str(exc)
        model_name = "mock-problem-resolver"

    latency_ms = int((time.time() - started_at) * 1000)
    results = [item for item in ordered_results if item is not None]
    SERVICE_METRICS.record_node(
        "resolve_request",
        status="success",
        duration_ms=(time.time() - started_at) * 1000,
    )
    response = {
        "code": 0,
        "message": "ok",
        "data": results,
        "model": model_name,
        "mode": SETTINGS.mode,
        "effectiveMode": state["effectiveMode"],
        "warning": state["warning"],
        "latencyMs": latency_ms,
    }
    if SETTINGS.return_raw and raw_output:
        response["raw"] = raw_output
    return json_utf8_response(response)


@app.exception_handler(Exception)
async def unhandled_exception_handler(_: Request, exc: Exception) -> JSONResponse:
    logger.exception("unhandled exception")
    SERVICE_METRICS.record_node(
        "resolve_request",
        status="failure",
        duration_ms=0.0,
    )
    return json_utf8_response(
        {
            "code": 1,
            "message": str(exc),
            "data": [],
        }
    )


if __name__ == "__main__":
    uvicorn.run(app, host=SETTINGS.host, port=SETTINGS.port)
