from __future__ import annotations

from dataclasses import dataclass
import os
import re

from services.common.text_resources import BUSINESS_TERMS, SYNONYM_GROUPS


SPEAKER_PREFIX_PATTERN = re.compile(r"^((?:\u5ba2\u670d|\u5ba2\u6237|\u7528\u6237)[:\uff1a]\s*)")
FRAGMENT_SPLIT_PATTERN = re.compile(r"([,，.。!！?？;；:\s]+)")
REPEATED_PUNCTUATION_PATTERN = re.compile(r"([,，.。!！?？;；])\1{1,}")
MULTI_SPACE_PATTERN = re.compile(r"[ \t]{2,}")


@dataclass(frozen=True)
class PreprocessSettings:
    max_edit_distance: int = 1
    enable_term_correction: bool = True

    @classmethod
    def from_env(cls) -> "PreprocessSettings":
        max_distance = int(os.getenv("TEXT_PREPROCESS_MAX_EDIT_DISTANCE", "1"))
        enable_correction = os.getenv(
            "TEXT_PREPROCESS_ENABLE_TERM_CORRECTION",
            "true",
        ).strip().lower() in {"1", "true", "yes", "on"}
        return cls(
            max_edit_distance=max(0, max_distance),
            enable_term_correction=enable_correction,
        )


@dataclass(frozen=True)
class PreprocessResult:
    text: str
    typo_corrections: tuple[str, ...]
    synonym_hits: tuple[str, ...]
    duplicate_lines_removed: int
    punctuation_collapsed: int

    @property
    def changed(self) -> bool:
        return (
            bool(self.typo_corrections)
            or bool(self.synonym_hits)
            or self.duplicate_lines_removed > 0
            or self.punctuation_collapsed > 0
        )


DEFAULT_PREPROCESS_SETTINGS = PreprocessSettings.from_env()

_VARIANT_TO_CANONICAL = {
    variant: canonical
    for canonical, variants in SYNONYM_GROUPS.items()
    for variant in variants
}


def normalize_for_cache(text: str) -> str:
    normalized = text.replace("\r\n", "\n").replace("\r", "\n")
    normalized = normalized.replace("\u3000", " ")
    normalized = REPEATED_PUNCTUATION_PATTERN.sub(r"\1", normalized)
    normalized = MULTI_SPACE_PATTERN.sub(" ", normalized)
    normalized = "\n".join(part.strip() for part in normalized.split("\n"))
    normalized = normalized.strip().lower()
    for variant, canonical in _VARIANT_TO_CANONICAL.items():
        normalized = normalized.replace(variant.lower(), canonical.lower())
    return normalized


def preprocess_dialogue(
    text: str,
    settings: PreprocessSettings = DEFAULT_PREPROCESS_SETTINGS,
) -> PreprocessResult:
    normalized = text.replace("\r\n", "\n").replace("\r", "\n").replace("\u3000", " ")
    deduped_lines: list[str] = []
    duplicate_lines_removed = 0
    punctuation_collapsed = 0
    typo_corrections: list[str] = []
    synonym_hits: list[str] = []
    previous_normalized_line = ""

    for raw_line in normalized.split("\n"):
        line = raw_line.strip()
        if not line:
            continue
        line = MULTI_SPACE_PATTERN.sub(" ", line)
        line, collapsed = _collapse_punctuation(line)
        punctuation_collapsed += collapsed
        if normalize_for_cache(line) == previous_normalized_line:
            duplicate_lines_removed += 1
            continue
        previous_normalized_line = normalize_for_cache(line)

        speaker_prefix = ""
        speaker_match = SPEAKER_PREFIX_PATTERN.match(line)
        if speaker_match:
            speaker_prefix = speaker_match.group(1)
            body = line[len(speaker_prefix):]
        else:
            body = line

        body, line_corrections = _apply_term_corrections(body, settings)
        body, line_synonyms = _apply_synonym_mapping(body)
        typo_corrections.extend(line_corrections)
        synonym_hits.extend(line_synonyms)
        deduped_lines.append(f"{speaker_prefix}{body}".strip())

    return PreprocessResult(
        text="\n".join(deduped_lines),
        typo_corrections=tuple(typo_corrections),
        synonym_hits=tuple(synonym_hits),
        duplicate_lines_removed=duplicate_lines_removed,
        punctuation_collapsed=punctuation_collapsed,
    )


def _collapse_punctuation(text: str) -> tuple[str, int]:
    replacements = 0

    def replace(match: re.Match[str]) -> str:
        nonlocal replacements
        replacements += 1
        return match.group(1)

    return REPEATED_PUNCTUATION_PATTERN.sub(replace, text), replacements


def _apply_synonym_mapping(text: str) -> tuple[str, list[str]]:
    mapped_text = text
    hits: list[str] = []
    for variant, canonical in _VARIANT_TO_CANONICAL.items():
        if variant in mapped_text and canonical not in mapped_text:
            mapped_text = mapped_text.replace(variant, canonical)
            hits.append(f"{variant}->{canonical}")
    return mapped_text, hits


def _apply_term_corrections(
    text: str,
    settings: PreprocessSettings,
) -> tuple[str, list[str]]:
    if not settings.enable_term_correction or settings.max_edit_distance <= 0:
        return text, []

    corrected_parts: list[str] = []
    corrections: list[str] = []

    for fragment in FRAGMENT_SPLIT_PATTERN.split(text):
        if not fragment or FRAGMENT_SPLIT_PATTERN.fullmatch(fragment):
            corrected_parts.append(fragment)
            continue
        corrected_fragment = fragment
        if 2 <= len(fragment) <= 8:
            candidate = _best_business_term(fragment, settings.max_edit_distance)
            if candidate is not None and candidate != fragment:
                corrections.append(f"{fragment}->{candidate}")
                corrected_fragment = candidate
        corrected_parts.append(corrected_fragment)

    return "".join(corrected_parts), corrections


def _best_business_term(fragment: str, max_distance: int) -> str | None:
    best_term: str | None = None
    best_distance: int | None = None
    best_length_gap: int | None = None
    for term in BUSINESS_TERMS:
        if abs(len(term) - len(fragment)) > max_distance:
            continue
        distance = _levenshtein_distance(fragment, term)
        if distance > max_distance:
            continue
        length_gap = abs(len(term) - len(fragment))
        if (
            best_distance is None
            or distance < best_distance
            or (distance == best_distance and best_length_gap is not None and length_gap < best_length_gap)
        ):
            best_distance = distance
            best_length_gap = length_gap
            best_term = term
        elif (
            distance == best_distance
            and best_length_gap is not None
            and length_gap == best_length_gap
            and best_term != term
        ):
            return None
    return best_term


def _levenshtein_distance(left: str, right: str) -> int:
    if left == right:
        return 0
    if not left:
        return len(right)
    if not right:
        return len(left)

    previous_row = list(range(len(right) + 1))
    for i, left_char in enumerate(left, start=1):
        current_row = [i]
        for j, right_char in enumerate(right, start=1):
            insertions = current_row[j - 1] + 1
            deletions = previous_row[j] + 1
            substitutions = previous_row[j - 1] + (left_char != right_char)
            current_row.append(min(insertions, deletions, substitutions))
        previous_row = current_row
    return previous_row[-1]
