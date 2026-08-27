from __future__ import annotations

from dataclasses import dataclass

from services.common.text_processing import normalize_for_cache
from services.common.text_resources import RULE_PHRASE_GROUPS


@dataclass(frozen=True)
class RuleMatch:
    name: str
    phrase: str
    reason: str


_RULE_REASONS = {
    "follow_up_contact": "\u5ba2\u670d\u4ec5\u627f\u8bfa\u540e\u7eed\u8054\u7cfb\u6216\u56de\u7535\uff0c\u5f53\u524d\u95ee\u9898\u4ecd\u9700\u540e\u7eed\u8ddf\u8fdb",
    "already_noted": "\u5ba2\u670d\u4ec5\u8868\u793a\u5df2\u5907\u6ce8\u6216\u5df2\u8bb0\u5f55\uff0c\u5f53\u524d\u95ee\u9898\u5c1a\u672a\u786e\u8ba4\u89e3\u51b3",
    "waiting_effective": "\u5ba2\u670d\u660e\u786e\u8868\u793a\u9700\u7b49\u5f85\u751f\u6548\uff0c\u5f53\u524d\u95ee\u9898\u5c1a\u672a\u5373\u65f6\u89e3\u51b3",
}


def match_resolution_rule(answer_text: str) -> RuleMatch | None:
    normalized_answer = normalize_for_cache(answer_text)
    if not normalized_answer:
        return None

    for rule_name, phrases in RULE_PHRASE_GROUPS.items():
        for phrase in phrases:
            if normalize_for_cache(phrase) in normalized_answer:
                return RuleMatch(
                    name=rule_name,
                    phrase=phrase,
                    reason=_RULE_REASONS[rule_name],
                )
    return None
