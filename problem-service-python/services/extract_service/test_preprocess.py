import unittest

from services.common.text_processing import preprocess_dialogue


class ExtractPreprocessTest(unittest.TestCase):
    def test_preprocess_applies_typo_fix_synonym_and_noise_cleanup(self) -> None:
        raw_text = (
            "\u5ba2\u670d\uff1a\u5df1\u5907\u6ce8\uff01\uff01\n"
            "\u5ba2\u670d\uff1a\u5df1\u5907\u6ce8\uff01\uff01\n"
            "\u5ba2\u6237\uff1a\u540e\u9762\u8054\u7cfb\u6211\u5417\uff1f\uff1f"
        )

        result = preprocess_dialogue(raw_text)

        self.assertIn("\u5df2\u5907\u6ce8", result.text)
        self.assertIn("\u540e\u7eed\u8054\u7cfb", result.text)
        self.assertEqual(1, result.duplicate_lines_removed)
        self.assertGreaterEqual(result.punctuation_collapsed, 2)
        self.assertTrue(result.changed)


if __name__ == "__main__":
    unittest.main()
