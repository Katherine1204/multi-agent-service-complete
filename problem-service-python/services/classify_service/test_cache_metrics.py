import unittest
from unittest.mock import patch

from services.classify_service.app import main as classify_main


class RagCacheTest(unittest.TestCase):
    def test_retrieval_cache_reuses_normalized_query(self) -> None:
        retriever = classify_main.KnowledgeRetriever()
        retriever._loaded = True
        compute_calls: list[str] = []
        expected_hit = [
            classify_main.RetrievalHit(
                item=classify_main.KnowledgeItem(
                    code="05-003",
                    major_code="05",
                    minor_code="003",
                    major_title="test",
                    minor_title="test",
                    source="test",
                    body="test",
                    retrieval_text="test",
                ),
                score=3.0,
            )
        ]

        def compute(query_text: str, top_k: int):
            compute_calls.append(f"{top_k}:{query_text}")
            return expected_hit

        with patch.object(retriever, "_retrieve_uncached", side_effect=compute):
            first = retriever.retrieve("  \u8d44\u8d39\u8d39\u7528  ", top_k=2)
            second = retriever.retrieve("\u8d44\u8d39\u8d39\u7528", top_k=2)

        self.assertEqual(expected_hit, first)
        self.assertEqual(expected_hit, second)
        self.assertEqual(1, len(compute_calls))
        snapshot = retriever.cache_snapshot
        self.assertEqual(1, snapshot["misses"])
        self.assertEqual(1, snapshot["hits"])
        self.assertEqual(1, snapshot["size"])


if __name__ == "__main__":
    unittest.main()
