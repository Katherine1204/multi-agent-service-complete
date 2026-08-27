import unittest

from services.problem_resolved_service.app import main as resolve_main


class ResolutionFrontRuleTest(unittest.TestCase):
    def item(self, answer: str) -> dict[str, str]:
        return {
            resolve_main.KEY_TARGET_PROBLEM: "\u8fd8\u4f1a\u4e0d\u4f1a\u6263\u8d39",
            resolve_main.KEY_ANSWER: answer,
            resolve_main.KEY_VALID: resolve_main.YES,
            resolve_main.KEY_RAW_SUMMARY: "\u5ba2\u6237\u8be2\u95ee\u540e\u7eed\u8d44\u8d39",
            resolve_main.KEY_EXPLAIN: "\u5ba2\u6237\u62c5\u5fc3\u4ea7\u751f\u989d\u5916\u8d39\u7528",
        }

    def test_front_rules_mark_follow_up_note_and_waiting_as_unresolved(self) -> None:
        ordered_results, remaining = resolve_main.apply_front_rules(
            [
                self.item("\u6211\u5148\u5e2e\u60a8\u5907\u6ce8\uff0c\u540e\u7eed\u4f1a\u6709\u4e13\u5458\u8054\u7cfb\u60a8"),
                self.item("\u8fd9\u4e2a\u5957\u9910\u9700\u8981\u7b49\u5f85\u751f\u6548"),
                self.item("\u4e0d\u4f1a\u989d\u5916\u6536\u8d39"),
            ]
        )

        self.assertEqual(1, len(remaining))
        self.assertEqual(resolve_main.NO, ordered_results[0][resolve_main.KEY_RESOLVED])
        self.assertEqual(resolve_main.NO, ordered_results[1][resolve_main.KEY_RESOLVED])
        self.assertIsNone(ordered_results[2])


if __name__ == "__main__":
    unittest.main()
