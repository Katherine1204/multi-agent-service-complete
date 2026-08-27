import unittest
from unittest.mock import patch

from services.classify_service.app import main as classify_main


class ConfidenceMechanismTest(unittest.TestCase):
    def classification_record(
        self,
        confidence: object = "high",
        confidence_reason: object = "",
        major_code: str = "05",
        major_name: str = "费用类",
        minor_code: str = "003",
        minor_name: str = "长期费用类",
    ) -> dict[str, object]:
        return {
            classify_main.KEY_TARGET_PROBLEM: "是否会额外收费",
            classify_main.KEY_MAJOR_CODE: major_code,
            classify_main.KEY_MAJOR_NAME: major_name,
            classify_main.KEY_MINOR_CODE: minor_code,
            classify_main.KEY_MINOR_NAME: minor_name,
            classify_main.KEY_ANSWER: "不会额外收费。",
            classify_main.KEY_RAW_SUMMARY: "客户询问后续费用",
            classify_main.KEY_EXPLAIN: "客户担心产生额外费用",
            classify_main.KEY_CONFIDENCE: confidence,
            classify_main.KEY_CONFIDENCE_REASON: confidence_reason,
        }

    def problem_record(self, problem: str = "是否会额外收费") -> dict[str, str]:
        return {
            classify_main.KEY_PROBLEM: problem,
            classify_main.KEY_RAW_SUMMARY: "客户询问后续费用",
            classify_main.KEY_EXPLAIN: "客户担心产生额外费用",
        }

    def test_confidence_is_stripped_lowercased_and_restricted(self) -> None:
        self.assertEqual("high", classify_main.normalize_confidence(" HIGH "))
        self.assertEqual("medium", classify_main.normalize_confidence(" Medium "))
        self.assertEqual("low", classify_main.normalize_confidence(" low "))
        self.assertEqual("low", classify_main.normalize_confidence(None))
        self.assertEqual("low", classify_main.normalize_confidence(""))
        self.assertEqual("low", classify_main.normalize_confidence("certain"))

    def test_normalizer_keeps_valid_confidence_and_fails_closed(self) -> None:
        normalized = classify_main.normalize_classify_result([
            self.classification_record(" MEDIUM ", "不应保留的旧原因"),
            self.classification_record("unexpected", "命中明确且唯一"),
        ])

        self.assertEqual("medium", normalized[0][classify_main.KEY_CONFIDENCE])
        self.assertEqual("", normalized[0][classify_main.KEY_CONFIDENCE_REASON])
        self.assertEqual("low", normalized[1][classify_main.KEY_CONFIDENCE])
        self.assertEqual(
            classify_main.INVALID_CONFIDENCE_REASON,
            normalized[1][classify_main.KEY_CONFIDENCE_REASON],
        )

    def test_normalizer_rejects_records_without_classification_business_fields(self) -> None:
        fallback_problem = self.problem_record()
        invalid_payloads = [
            [{}],
            [{classify_main.KEY_CONFIDENCE: "low"}],
            [{
                classify_main.KEY_TARGET_PROBLEM: "是否会额外收费",
                classify_main.KEY_RAW_SUMMARY: "客户询问后续费用",
                classify_main.KEY_EXPLAIN: "客户担心产生额外费用",
                classify_main.KEY_CONFIDENCE: "low",
                classify_main.KEY_CONFIDENCE_REASON: "分类依据不足",
            }],
        ]

        for payload in invalid_payloads:
            with self.subTest(payload=payload):
                self.assertEqual(
                    [],
                    classify_main.normalize_classify_result(
                        payload,
                        fallback_problem,
                    ),
                )

        mixed = classify_main.normalize_classify_result(
            [{}, self.classification_record("high")],
            fallback_problem,
        )
        self.assertEqual(1, len(mixed))
        self.assertEqual("05", mixed[0][classify_main.KEY_MAJOR_CODE])

    def test_low_confidence_reason_is_trimmed_and_missing_reason_gets_default(self) -> None:
        finalized = classify_main.finalize_classification_results([
            self.classification_record("low", "  存在多个\n相近分类候选  "),
            self.classification_record("low", ""),
            self.classification_record("low", {"reason": "非字符串原因"}),
            self.classification_record("low", "x" * 320),
        ])

        self.assertEqual(
            "存在多个 相近分类候选",
            finalized[0][classify_main.KEY_CONFIDENCE_REASON],
        )
        self.assertEqual(
            classify_main.DEFAULT_LOW_CONFIDENCE_REASON,
            finalized[1][classify_main.KEY_CONFIDENCE_REASON],
        )
        self.assertEqual(
            classify_main.DEFAULT_LOW_CONFIDENCE_REASON,
            finalized[2][classify_main.KEY_CONFIDENCE_REASON],
        )
        self.assertEqual(
            300,
            len(finalized[3][classify_main.KEY_CONFIDENCE_REASON]),
        )

    def test_new_classification_is_always_low_confidence(self) -> None:
        records = [
            self.classification_record("high", major_code="00"),
            self.classification_record("high", minor_code="000"),
            self.classification_record("high", major_name="新分类"),
            self.classification_record("high", minor_name="新分类"),
        ]

        finalized = classify_main.finalize_classification_results(records)

        for record in finalized:
            self.assertEqual("low", record[classify_main.KEY_CONFIDENCE])
            self.assertEqual(
                classify_main.NEW_CATEGORY_CONFIDENCE_REASON,
                record[classify_main.KEY_CONFIDENCE_REASON],
            )
            self.assertEqual("需人工复核", record[classify_main.KEY_REVIEW_STATUS])

    def test_review_status_is_added_after_results_are_merged(self) -> None:
        finalized = classify_main.finalize_classification_results([
            self.classification_record("high", "不应保留"),
            self.classification_record("medium", "不应保留"),
            self.classification_record("low", "分类证据不足"),
            self.classification_record(None),
        ])

        self.assertEqual("", finalized[0][classify_main.KEY_REVIEW_STATUS])
        self.assertEqual("", finalized[1][classify_main.KEY_REVIEW_STATUS])
        self.assertEqual("需人工复核", finalized[2][classify_main.KEY_REVIEW_STATUS])
        self.assertEqual("需人工复核", finalized[3][classify_main.KEY_REVIEW_STATUS])
        self.assertEqual("", finalized[0][classify_main.KEY_CONFIDENCE_REASON])
        self.assertEqual("", finalized[1][classify_main.KEY_CONFIDENCE_REASON])
        self.assertEqual("分类证据不足", finalized[2][classify_main.KEY_CONFIDENCE_REASON])
        self.assertEqual(
            classify_main.INVALID_CONFIDENCE_REASON,
            finalized[3][classify_main.KEY_CONFIDENCE_REASON],
        )

    def test_rag_records_fail_closed_even_when_a_hit_exists(self) -> None:
        knowledge = classify_main.KnowledgeItem(
            code="05-003",
            major_code="05",
            minor_code="003",
            major_title="费用类",
            minor_title="长期费用类",
            source="test",
            body="test",
            retrieval_text="test",
        )
        hit = classify_main.RetrievalHit(
            item=knowledge,
            score=max(classify_main.SETTINGS.rag_min_score, 1.0),
        )

        record = classify_main.rag_record_from_hit(
            self.problem_record(),
            "不会额外收费。",
            hit,
        )

        self.assertEqual("low", record[classify_main.KEY_CONFIDENCE])
        self.assertEqual(
            classify_main.RAG_ONLY_CONFIDENCE_REASON,
            record[classify_main.KEY_CONFIDENCE_REASON],
        )

    def test_mock_merge_marks_rag_result_for_manual_review(self) -> None:
        with patch.object(classify_main.KNOWLEDGE_RETRIEVER, "retrieve", return_value=[]):
            results, _ = classify_main.mock_classify("", [self.problem_record()])

        self.assertEqual("low", results[0][classify_main.KEY_CONFIDENCE])
        self.assertEqual(
            classify_main.NEW_CATEGORY_CONFIDENCE_REASON,
            results[0][classify_main.KEY_CONFIDENCE_REASON],
        )
        self.assertEqual("需人工复核", results[0][classify_main.KEY_REVIEW_STATUS])

    def test_hf_merge_marks_fallback_but_not_high_confidence_result(self) -> None:
        classifier = classify_main.HFClassifier()
        high_result = self.classification_record("high", "不应保留的旧原因")
        fallback_result = classify_main.fallback_record(
            self.problem_record("未匹配的问题"),
            "",
        )

        def generate_batch(
            _info: str,
            prepared_batch: list[classify_main.PreparedClassification],
        ) -> list[tuple[list[dict[str, object]], dict[str, object]]]:
            generated = []
            for prepared in prepared_batch:
                if prepared.problem_item[classify_main.KEY_PROBLEM] == "未匹配的问题":
                    generated.append(([fallback_result], {"fallback": True}))
                else:
                    generated.append(([high_result], {}))
            return generated

        with (
            patch.object(classify_main.KNOWLEDGE_RETRIEVER, "retrieve", return_value=[]),
            patch.object(
                classifier,
                "_generate_batch",
                side_effect=generate_batch,
            ),
        ):
            results, _ = classifier.classify(
                "",
                [
                    self.problem_record(),
                    self.problem_record("未匹配的问题"),
                ],
            )

        self.assertEqual("high", results[0][classify_main.KEY_CONFIDENCE])
        self.assertEqual("", results[0][classify_main.KEY_CONFIDENCE_REASON])
        self.assertEqual("", results[0][classify_main.KEY_REVIEW_STATUS])
        self.assertEqual("low", results[1][classify_main.KEY_CONFIDENCE])
        self.assertEqual(
            classify_main.NEW_CATEGORY_CONFIDENCE_REASON,
            results[1][classify_main.KEY_CONFIDENCE_REASON],
        )
        self.assertEqual("需人工复核", results[1][classify_main.KEY_REVIEW_STATUS])

    def test_prompts_request_confidence_but_not_model_review_status(self) -> None:
        prompts = [
            classify_main.build_prompt("", "{}", ""),
            classify_main.build_java_aligned_prompt("", "{}", ""),
        ]

        for prompt in prompts:
            self.assertIn('"confidence"', prompt)
            self.assertIn('"confidenceReason"', prompt)
            self.assertIn('"high"', prompt)
            self.assertIn('"medium"', prompt)
            self.assertIn('"low"', prompt)
            self.assertIn('"00"', prompt)
            self.assertIn('"000"', prompt)
            self.assertIn(
                'must contain one short, verifiable reason'
                if "Rules:" in prompt
                else '必须用一句简短、可核验的话说明低置信度原因',
                prompt,
            )
            self.assertIn('Do not output "reviewStatus"' if "Rules:" in prompt else '不要输出 "reviewStatus"', prompt)


if __name__ == "__main__":
    unittest.main()
