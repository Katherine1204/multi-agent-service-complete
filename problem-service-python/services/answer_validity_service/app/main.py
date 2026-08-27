# -*- coding: utf-8 -*-

import asyncio
import json
import logging
import os
import re
import threading
import time
from collections import Counter
from pathlib import Path
from typing import Any

import uvicorn
from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel
from services.common.async_timeout import run_blocking_with_timeout
from services.common.metrics import MetricsRegistry


logging.basicConfig(
    level=getattr(logging, os.getenv("LOG_LEVEL", "INFO").upper(), logging.INFO),
    format="%(asctime)s %(levelname)s %(name)s - %(message)s",
)
logger = logging.getLogger("answer-validity-service")
SERVICE_METRICS = MetricsRegistry("answer_validity_service")


KEY_TARGET_PROBLEM = "针对的问题"
KEY_MAJOR_CODE = "问题大类编号"
KEY_MAJOR_NAME = "问题大类名称"
KEY_MINOR_CODE = "问题小类编号"
KEY_MINOR_NAME = "问题小类名称"
KEY_ANSWER = "客服回答"
KEY_VALID = "判断回答是否有效"
KEY_REASON = "判断原因"
KEY_RAW_SUMMARY = "原文摘要"
KEY_EXPLAIN = "解释"


class ValidateRequest(BaseModel):
    info: str = ""
    rag: Any | None = None
    items: Any | None = None
    data: Any | None = None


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

    subdirs = [item for item in candidate.iterdir() if item.is_dir()]
    for subdir in subdirs:
        if (subdir / "adapter_model.safetensors").exists():
            return str(subdir)
    return str(candidate)


def default_adapter_dir() -> str:
    candidates = [
        r"E:\hangdong_tool\model\validity\customer_service_validity_500_dataset",
        r"E:\hangdong_tool\model\validity",
    ]
    for candidate in candidates:
        resolved = resolve_adapter_dir(candidate)
        if Path(resolved).exists():
            return resolved
    return resolve_adapter_dir(candidates[0])


class Settings:
    mode = os.getenv("VALIDATOR_MODE", "mock").strip().lower()
    host = os.getenv("HOST", "127.0.0.1")
    port = int(os.getenv("PORT", "9003"))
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
    execution_timeout_seconds = float(os.getenv("VALIDATE_EXECUTION_TIMEOUT_SECONDS", "110"))


SETTINGS = Settings()
app = FastAPI(title="Answer Validity Service", version="1.0.0")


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
            warning = "torch is unavailable, falling back to heuristic validity validation"
        elif not runtime["cudaAvailable"] and not SETTINGS.hf_allow_cpu:
            effective_mode = "mock-fallback"
            warning = "CUDA is unavailable, falling back to heuristic validity validation"
        elif not runtime["cudaAvailable"] and SETTINGS.hf_allow_cpu:
            effective_mode = "hf-cpu"
            warning = "CUDA is unavailable, hf validator will run on CPU and may be very slow"

    return {
        "effectiveMode": effective_mode,
        "warning": warning,
        **runtime,
    }


def json_utf8_response(payload: dict[str, Any]) -> JSONResponse:
    return JSONResponse(
        content=payload,
        media_type="application/json",
        headers={"Content-Type": "application/json; charset=utf-8"},
    )


def count_trace_fallbacks(traces: list[dict[str, Any]]) -> int:
    return sum(1 for trace in traces if trace.get("fallback"))


def clean_result(raw: str | None) -> str | None:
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


def has_payload_value(value: Any) -> bool:
    if value is None:
        return False
    if isinstance(value, str):
        return bool(value.strip())
    if isinstance(value, (list, tuple, set, dict)):
        return bool(value)
    return True


def pick_payload(*values: Any) -> Any:
    for value in values:
        if has_payload_value(value):
            return value
    return None


def normalize_valid_flag(value: Any, default: str = "") -> str:
    text = str(value or "").strip()
    if not text:
        return default
    lowered = text.lower()
    if lowered in {"是", "yes", "y", "true", "1", "有效", "相关"}:
        return "是"
    if lowered in {"否", "no", "n", "false", "0", "无效", "不相关"}:
        return "否"
    if "有效" in text and "无效" not in text:
        return "是"
    if "无效" in text or "不相关" in text or "答非所问" in text:
        return "否"
    return text


def canonical_rag_item(item: Any) -> dict[str, str]:
    if not isinstance(item, dict):
        return {
            KEY_TARGET_PROBLEM: "",
            KEY_MAJOR_CODE: "",
            KEY_MAJOR_NAME: "",
            KEY_MINOR_CODE: "",
            KEY_MINOR_NAME: "",
            KEY_ANSWER: "",
            KEY_VALID: "",
            KEY_REASON: "",
            KEY_RAW_SUMMARY: "",
            KEY_EXPLAIN: "",
        }
    return {
        KEY_TARGET_PROBLEM: first_non_blank(item.get(KEY_TARGET_PROBLEM), item.get("问题"), item.get("问题内容")),
        KEY_MAJOR_CODE: first_non_blank(item.get(KEY_MAJOR_CODE), item.get("大类编号")),
        KEY_MAJOR_NAME: first_non_blank(item.get(KEY_MAJOR_NAME), item.get("大类名称")),
        KEY_MINOR_CODE: first_non_blank(item.get(KEY_MINOR_CODE), item.get("小类编号")),
        KEY_MINOR_NAME: first_non_blank(item.get(KEY_MINOR_NAME), item.get("小类名称")),
        KEY_ANSWER: first_non_blank(item.get(KEY_ANSWER), item.get("客服回复"), item.get("回答")),
        KEY_VALID: normalize_valid_flag(item.get(KEY_VALID), ""),
        KEY_REASON: first_non_blank(item.get(KEY_REASON)),
        KEY_RAW_SUMMARY: first_non_blank(item.get(KEY_RAW_SUMMARY), item.get("摘要")),
        KEY_EXPLAIN: first_non_blank(item.get(KEY_EXPLAIN), item.get("分析"), item.get("说明")),
    }


def normalize_rag_payload(payload: Any) -> list[dict[str, str]]:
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
        if "data" in payload and isinstance(payload["data"], (list, dict)):
            payload = payload["data"]
        elif "items" in payload and isinstance(payload["items"], (list, dict)):
            payload = payload["items"]
        elif "rag" in payload and isinstance(payload["rag"], (list, dict)):
            payload = payload["rag"]
        else:
            payload = [payload]

    if not isinstance(payload, list):
        return []

    normalized: list[dict[str, str]] = []
    for item in payload:
        canonical = canonical_rag_item(item)
        if any(canonical.values()):
            normalized.append(canonical)
    return normalized


def normalize_validate_result(payload: Any, fallback_item: dict[str, str] | None = None) -> list[dict[str, str]]:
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
        if "data" in payload and isinstance(payload["data"], (list, dict)):
            payload = payload["data"]
        else:
            payload = [payload]

    if not isinstance(payload, list):
        return []

    fallback_item = fallback_item or canonical_rag_item({})
    normalized: list[dict[str, str]] = []
    for item in payload:
        if not isinstance(item, dict):
            continue
        record = {
            KEY_TARGET_PROBLEM: first_non_blank(item.get(KEY_TARGET_PROBLEM), fallback_item.get(KEY_TARGET_PROBLEM)),
            KEY_MAJOR_CODE: first_non_blank(item.get(KEY_MAJOR_CODE), fallback_item.get(KEY_MAJOR_CODE)),
            KEY_MAJOR_NAME: first_non_blank(item.get(KEY_MAJOR_NAME), fallback_item.get(KEY_MAJOR_NAME)),
            KEY_MINOR_CODE: first_non_blank(item.get(KEY_MINOR_CODE), fallback_item.get(KEY_MINOR_CODE)),
            KEY_MINOR_NAME: first_non_blank(item.get(KEY_MINOR_NAME), fallback_item.get(KEY_MINOR_NAME)),
            KEY_ANSWER: first_non_blank(item.get(KEY_ANSWER), fallback_item.get(KEY_ANSWER)),
            KEY_VALID: normalize_valid_flag(item.get(KEY_VALID), fallback_item.get(KEY_VALID, "")),
            KEY_REASON: first_non_blank(item.get(KEY_REASON), fallback_item.get(KEY_REASON)),
            KEY_RAW_SUMMARY: first_non_blank(item.get(KEY_RAW_SUMMARY), fallback_item.get(KEY_RAW_SUMMARY)),
            KEY_EXPLAIN: first_non_blank(item.get(KEY_EXPLAIN), fallback_item.get(KEY_EXPLAIN)),
        }
        if any(record.values()):
            normalized.append(record)
    return normalized


def salvage_validity_items(text: str, fallback_item: dict[str, str] | None = None) -> list[dict[str, str]]:
    normalized_text = normalize_json_like_text(text)
    salvaged: list[dict[str, str]] = []
    seen: set[tuple[str, str, str]] = set()

    for snippet in collect_nested_object_snippets(normalized_text):
        try:
            parsed = json.loads(snippet)
        except Exception:
            continue

        for item in normalize_validate_result([parsed], fallback_item):
            key = (
                item.get(KEY_TARGET_PROBLEM, ""),
                item.get(KEY_ANSWER, ""),
                item.get(KEY_VALID, ""),
            )
            if key in seen:
                continue
            seen.add(key)
            salvaged.append(item)

    return salvaged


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


def build_default_invalid_item(reason: str) -> dict[str, str]:
    return {
        KEY_TARGET_PROBLEM: "",
        KEY_MAJOR_CODE: "",
        KEY_MAJOR_NAME: "",
        KEY_MINOR_CODE: "",
        KEY_MINOR_NAME: "",
        KEY_ANSWER: "",
        KEY_VALID: "否",
        KEY_REASON: reason,
        KEY_RAW_SUMMARY: "",
        KEY_EXPLAIN: "",
    }


def build_validity_record(item: dict[str, str], valid: str, reason: str) -> dict[str, str]:
    return {
        KEY_TARGET_PROBLEM: item.get(KEY_TARGET_PROBLEM, ""),
        KEY_MAJOR_CODE: item.get(KEY_MAJOR_CODE, ""),
        KEY_MAJOR_NAME: item.get(KEY_MAJOR_NAME, ""),
        KEY_MINOR_CODE: item.get(KEY_MINOR_CODE, ""),
        KEY_MINOR_NAME: item.get(KEY_MINOR_NAME, ""),
        KEY_ANSWER: item.get(KEY_ANSWER, ""),
        KEY_VALID: normalize_valid_flag(valid, "否"),
        KEY_REASON: reason,
        KEY_RAW_SUMMARY: item.get(KEY_RAW_SUMMARY, ""),
        KEY_EXPLAIN: item.get(KEY_EXPLAIN, ""),
    }


def answer_is_low_information(answer: str) -> bool:
    if not answer.strip():
        return True

    low_signal_patterns = [
        "您好",
        "谢谢",
        "感谢",
        "请稍等",
        "稍等",
        "还有其他",
        "生活愉快",
        "祝您",
        "不客气",
        "帮到您",
        "再见",
    ]
    compact = re.sub(r"\s+", "", answer)
    return all(token not in compact for token in ("费", "套餐", "流量", "活动", "办理", "退订", "升级", "宽带", "号码", "优惠", "权益", "期限", "有效")) and any(
        pattern in compact for pattern in low_signal_patterns
    )


def mock_validate_one(item: dict[str, str]) -> dict[str, str]:
    answer = item.get(KEY_ANSWER, "").strip()
    if not answer:
        return build_validity_record(item, "否", "客服无回答")

    topic_text = " ".join([
        item.get(KEY_TARGET_PROBLEM, ""),
        item.get(KEY_RAW_SUMMARY, ""),
        item.get(KEY_EXPLAIN, ""),
    ]).strip()
    topic_tokens = tokenize_text(topic_text)
    answer_tokens = tokenize_text(answer)
    overlap = set(topic_tokens) & set(answer_tokens)

    if overlap:
        return build_validity_record(item, "是", "客服回答与用户问题属于同一话题")

    if answer_is_low_information(answer):
        return build_validity_record(item, "否", "客服回答信息不足，未直接回应问题")

    if len(answer) >= 8:
        return build_validity_record(item, "是", "客服回答与问题主题存在关联")

    return build_validity_record(item, "否", "客服回答过短，无法判断其与问题相关")


def mock_validate(items: list[dict[str, str]]) -> tuple[list[dict[str, str]], list[dict[str, Any]]]:
    results: list[dict[str, str]] = []
    traces: list[dict[str, Any]] = []

    for item in items:
        result = mock_validate_one(item)
        results.append(result)
        traces.append({
            "problem": item.get(KEY_TARGET_PROBLEM, ""),
            "answer": item.get(KEY_ANSWER, ""),
            "decision": result.get(KEY_VALID, ""),
            "reason": result.get(KEY_REASON, ""),
        })

    return results, traces


def build_prompt(one_rag_json: str, problem: str, answer: str) -> str:
    return f"""
/no_think
你是一个电信公司的客服总管。你将根据 RAG 输出对客服回答进行有效性判断。

=======================
【RAG 输出（仅一条）】
{one_rag_json}
=======================

【用户问题】
{problem}

【客服回答】
{answer}
=======================

你的任务：
1. 相关性判断：客服回答只要与用户问题主题相关、涉及同一话题，就算有效。无效情形：只有完全无关、答非所问时才判为无效。
2. 给出简洁且唯一的判断原因。
3. 所有字段必须齐全，字段内容不能缺失。
4. “问题大类编号 / 名称 / 小类编号 / 名称 / 原文摘要 / 解释”必须完整从 RAG 输入复制，不得修改。
5. “针对的问题”必须与传入的用户问题完全一致。
6. 严禁出现任何 JSON 之外的内容。

=======================
【严格输出格式，必须是 JSON 数组】
[
  {{
    "{KEY_TARGET_PROBLEM}": "",
    "{KEY_MAJOR_CODE}": "",
    "{KEY_MAJOR_NAME}": "",
    "{KEY_MINOR_CODE}": "",
    "{KEY_MINOR_NAME}": "",
    "{KEY_ANSWER}": "",
    "{KEY_VALID}": "",
    "{KEY_REASON}": "",
    "{KEY_RAW_SUMMARY}": "",
    "{KEY_EXPLAIN}": ""
  }}
]
=======================

绝对禁止输出注释、额外说明、自然语言，只能输出纯 JSON。
""".strip()


class HFValidator:
    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._loaded = False
        self._load_error: str | None = None
        self._tokenizer = None
        self._model = None

    @property
    def loaded(self) -> bool:
        return self._loaded

    @property
    def load_error(self) -> str | None:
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
        with self._lock:
            if self._loaded:
                return
            try:
                if not SETTINGS.base_model_dir:
                    raise ValueError("BASE_MODEL_DIR is not configured")

                from peft import PeftModel
                from transformers import AutoModelForCausalLM, AutoTokenizer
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
                logger.info("HF validator loaded successfully")
            except Exception as exc:
                self._load_error = str(exc)
                logger.exception("Failed to load HF validator")
                raise

    def _generate_one(self, item: dict[str, str]) -> tuple[list[dict[str, str]], dict[str, Any]]:
        self.ensure_loaded()

        import torch

        one_rag_json = json.dumps([item], ensure_ascii=False)
        prompt = build_prompt(
            one_rag_json,
            item.get(KEY_TARGET_PROBLEM, ""),
            item.get(KEY_ANSWER, ""),
        )
        tokenizer = self._tokenizer
        model = self._model

        messages = [
            {
                "role": "system",
                "content": "你是一个客服回答判断智能体。你只能输出合法 JSON，不要输出任何额外解释。",
            },
            {
                "role": "user",
                "content": prompt,
            },
        ]

        if hasattr(tokenizer, "apply_chat_template"):
            inputs = tokenizer.apply_chat_template(
                messages,
                tokenize=True,
                add_generation_prompt=True,
                return_tensors="pt",
                return_dict=True,
            )
        else:
            inputs = tokenizer(prompt, return_tensors="pt")

        if torch.cuda.is_available():
            inputs = {key: value.to(model.device) for key, value in inputs.items()}

        last_raw_text = ""
        last_error = None
        fallback = mock_validate_one(item)

        for attempt in range(SETTINGS.max_retries + 1):
            try:
                with torch.no_grad():
                    outputs = model.generate(
                        **inputs,
                        max_new_tokens=SETTINGS.max_new_tokens,
                        do_sample=False,
                        pad_token_id=tokenizer.eos_token_id,
                        eos_token_id=tokenizer.eos_token_id,
                        use_cache=True,
                        temperature=None,
                        top_p=None,
                        top_k=None,
                    )

                new_tokens = outputs[0][inputs["input_ids"].shape[1]:]
                raw_text = tokenizer.decode(new_tokens, skip_special_tokens=True)
                last_raw_text = raw_text
                logger.info("hf validity raw output preview=%s", raw_text[:1000] if raw_text else "<empty>")

                sanitized = normalize_json_like_text(raw_text)
                cleaned = extract_first_json_block(clean_json_text(sanitized))
                if cleaned:
                    parsed = json.loads(cleaned)
                    normalized = normalize_validate_result(parsed, item)
                    if normalized:
                        return normalized, {"raw": raw_text}

                salvaged = salvage_validity_items(sanitized, item)
                if salvaged:
                    logger.warning("hf validity salvaged %s items from partial output", len(salvaged))
                    return salvaged, {"raw": raw_text}

                raise ValueError("no validity items extracted from model output")
            except Exception as exc:
                last_error = exc
                logger.warning(
                    "hf validity parse failed on attempt %s/%s: %s",
                    attempt + 1,
                    SETTINGS.max_retries + 1,
                    exc,
                )
                if attempt >= SETTINGS.max_retries:
                    break

        logger.warning("hf validity falling back to heuristic result: %s", last_error)
        return [fallback], {"raw": last_raw_text, "fallback": True}

    def validate(self, items: list[dict[str, str]]) -> tuple[list[dict[str, str]], list[dict[str, Any]]]:
        all_results: list[dict[str, str]] = []
        traces: list[dict[str, Any]] = []

        for item in items:
            one_result, trace = self._generate_one(item)
            trace["problem"] = item.get(KEY_TARGET_PROBLEM, "")
            trace["answer"] = item.get(KEY_ANSWER, "")
            all_results.extend(one_result)
            traces.append(trace)

        return all_results, traces


HF_VALIDATOR = HFValidator()


@app.get("/health")
def health() -> dict[str, Any]:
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
        "loaded": HF_VALIDATOR.loaded,
        "loadError": HF_VALIDATOR.load_error,
        "executionTimeoutSeconds": SETTINGS.execution_timeout_seconds,
    }
    return json_utf8_response(payload)


@app.get("/metrics")
def metrics() -> JSONResponse:
    return json_utf8_response(
        {
            "code": 0,
            "message": "ok",
            "data": SERVICE_METRICS.snapshot(),
        }
    )


@app.post("/validate")
async def validate(request: Request, req: ValidateRequest | None = None) -> dict[str, Any]:
    start = time.time()
    try:
        raw_text = ""
        info = ""
        payload_source: Any = None

        if req is not None:
            info = req.info or ""
            payload_source = pick_payload(req.items, req.rag, req.data)
        else:
            raw_bytes = await request.body()
            raw_text = raw_bytes.decode("utf-8", errors="ignore").strip()
            if raw_text:
                try:
                    payload = json.loads(raw_text)
                    if isinstance(payload, dict):
                        info = str(payload.get("info", "")).strip()
                        payload_source = pick_payload(
                            payload.get("items"),
                            payload.get("rag"),
                            payload.get("data"),
                            payload.get("results"),
                        )
                    elif isinstance(payload, list):
                        payload_source = payload
                    elif isinstance(payload, str):
                        payload_source = payload
                except Exception:
                    payload_source = raw_text

        items = normalize_rag_payload(payload_source)

        logger.info("validate request raw body: %s", raw_text if raw_text else "<empty>")
        logger.info(
            "validate request parsed info length=%s preview=%s",
            len(info),
            info[:120] if info else "<empty>",
        )
        logger.info("validate request item count=%s", len(items))

        if not items:
            SERVICE_METRICS.increment("validate.emptyPayload")
            SERVICE_METRICS.record_node(
                "validate_request",
                status="success",
                duration_ms=(time.time() - start) * 1000,
            )
            response = {
                "code": 0,
                "message": "RAG 结果为空",
                "data": [build_default_invalid_item("RAG 结果为空")],
                "model": SETTINGS.mode,
                "effectiveMode": SETTINGS.mode,
                "latencyMs": int((time.time() - start) * 1000),
            }
            return json_utf8_response(response)

        if SETTINGS.mode == "mock":
            data, traces = mock_validate(items)
            fallback_count = count_trace_fallbacks(traces)
            if fallback_count:
                SERVICE_METRICS.increment("validate.fallback", fallback_count)
            response = {
                "code": 0,
                "message": "ok",
                "data": data,
                "model": "mock-answer-validity-validator",
                "effectiveMode": "mock",
                "latencyMs": int((time.time() - start) * 1000),
            }
            if SETTINGS.return_raw:
                response["raw"] = traces
            SERVICE_METRICS.record_node(
                "validate_request",
                status="success",
                duration_ms=(time.time() - start) * 1000,
            )
            return json_utf8_response(response)

        if SETTINGS.mode != "hf":
            SERVICE_METRICS.record_node(
                "validate_request",
                status="failure",
                duration_ms=(time.time() - start) * 1000,
            )
            return json_utf8_response({
                "code": 1,
                "message": f"unsupported VALIDATOR_MODE: {SETTINGS.mode}",
                "data": [],
                "model": SETTINGS.mode,
                "effectiveMode": SETTINGS.mode,
                "latencyMs": int((time.time() - start) * 1000),
            })

        runtime = hf_execution_state()
        if runtime["effectiveMode"] == "mock-fallback":
            logger.warning("hf mode fallback activated: %s", runtime["warning"])
            data, traces = mock_validate(items)
            SERVICE_METRICS.increment("validate.runtimeMockFallback")
            fallback_count = count_trace_fallbacks(traces)
            if fallback_count:
                SERVICE_METRICS.increment("validate.fallback", fallback_count)
            response = {
                "code": 0,
                "message": runtime["warning"] or "ok",
                "data": data,
                "model": "local-heuristic-validity-fallback",
                "effectiveMode": runtime["effectiveMode"],
                "latencyMs": int((time.time() - start) * 1000),
            }
            if SETTINGS.return_raw:
                response["raw"] = traces
            SERVICE_METRICS.record_node(
                "validate_request",
                status="success",
                duration_ms=(time.time() - start) * 1000,
            )
            return json_utf8_response(response)

        model_name = "qwen3-8b-lora-answer-validity"
        hf_started_at = time.time()
        try:
            data, traces = await run_blocking_with_timeout(
                lambda: HF_VALIDATOR.validate(items),
                timeout_seconds=SETTINGS.execution_timeout_seconds,
            )
            SERVICE_METRICS.record_node(
                "validate_hf_inference",
                status="success",
                duration_ms=(time.time() - hf_started_at) * 1000,
            )
        except asyncio.TimeoutError:
            SERVICE_METRICS.record_node(
                "validate_hf_inference",
                status="timeout",
                duration_ms=(time.time() - hf_started_at) * 1000,
            )
            SERVICE_METRICS.increment("validate.timeoutFallback")
            logger.warning(
                "validate hf execution timed out after %.3fs, fallback to mock validator",
                SETTINGS.execution_timeout_seconds,
            )
            data, traces = mock_validate(items)
            model_name = "mock-answer-validity-timeout-fallback"

        fallback_count = count_trace_fallbacks(traces)
        if fallback_count:
            SERVICE_METRICS.increment("validate.fallback", fallback_count)
        response = {
            "code": 0,
            "message": "ok",
            "data": data,
            "model": model_name,
            "effectiveMode": runtime["effectiveMode"],
            "latencyMs": int((time.time() - start) * 1000),
        }
        if SETTINGS.return_raw:
            response["raw"] = traces
        SERVICE_METRICS.record_node(
            "validate_request",
            status="success",
            duration_ms=(time.time() - start) * 1000,
        )
        return json_utf8_response(response)
    except Exception as exc:
        logger.exception("Answer validity validation failed")
        SERVICE_METRICS.record_node(
            "validate_request",
            status="failure",
            duration_ms=(time.time() - start) * 1000,
        )
        return json_utf8_response({
            "code": 1,
            "message": f"validate_failed: {exc}",
            "data": [],
            "model": SETTINGS.mode,
            "effectiveMode": SETTINGS.mode,
            "latencyMs": int((time.time() - start) * 1000),
        })


if __name__ == "__main__":
    uvicorn.run(app, host=SETTINGS.host, port=SETTINGS.port)
