from __future__ import annotations


BUSINESS_TERMS = (
    "\u5df2\u5907\u6ce8",
    "\u5907\u6ce8",
    "\u540e\u7eed\u8054\u7cfb",
    "\u7a0d\u540e\u8054\u7cfb",
    "\u56de\u7535",
    "\u7b49\u5f85\u751f\u6548",
    "\u6b21\u6708\u751f\u6548",
    "\u751f\u6548",
    "\u4fdd\u53f7",
    "\u5957\u9910",
    "\u6d41\u91cf",
    "\u6536\u8d39",
    "\u8d44\u8d39",
    "\u77ed\u4fe1",
    "\u516c\u4f17\u53f7",
    "\u5347\u7ea7",
)

SYNONYM_GROUPS: dict[str, tuple[str, ...]] = {
    "\u540e\u7eed\u8054\u7cfb": (
        "\u540e\u9762\u8054\u7cfb",
        "\u540e\u7eed\u4f1a\u8054\u7cfb",
        "\u540e\u7eed\u56de\u7535",
        "\u7a0d\u540e\u56de\u7535",
        "\u4e13\u5458\u8054\u7cfb",
        "\u7559\u610f\u63a5\u542c",
    ),
    "\u5df2\u5907\u6ce8": (
        "\u5df2\u7ecf\u5907\u6ce8",
        "\u7ed9\u60a8\u5907\u6ce8",
        "\u5e2e\u60a8\u5907\u6ce8",
        "\u8bb0\u5f55\u5907\u6ce8",
        "\u5907\u6ce8\u597d",
    ),
    "\u7b49\u5f85\u751f\u6548": (
        "\u9700\u8981\u751f\u6548",
        "\u751f\u6548\u540e",
        "\u6b21\u65e5\u751f\u6548",
        "\u7cfb\u7edf\u751f\u6548",
        "\u7b49\u5f85\u6fc0\u6d3b",
    ),
    "\u6536\u8d39": (
        "\u6263\u8d39",
        "\u8d44\u8d39",
        "\u8d39\u7528",
        "\u6536\u4ed8",
    ),
    "\u5957\u9910": (
        "\u5957\u9910\u6863\u4f4d",
        "\u4e1a\u52a1\u5957\u9910",
        "\u8d44\u8d39\u5957\u9910",
    ),
    "\u516c\u4f17\u53f7": (
        "\u5fae\u4fe1\u516c\u4f17\u53f7",
        "\u5fae\u4fe1\u53f7",
    ),
}

RULE_PHRASE_GROUPS: dict[str, tuple[str, ...]] = {
    "follow_up_contact": (
        "\u540e\u7eed\u8054\u7cfb",
        "\u7a0d\u540e\u8054\u7cfb",
        "\u7a0d\u540e\u56de\u7535",
        "\u540e\u7eed\u56de\u7535",
        "\u4e13\u5458\u8054\u7cfb",
        "\u7559\u610f\u63a5\u542c",
        "\u4f1a\u518d\u8054\u7cfb",
    ),
    "already_noted": (
        "\u5df2\u5907\u6ce8",
        "\u5e2e\u60a8\u5907\u6ce8",
        "\u7ed9\u60a8\u5907\u6ce8",
        "\u8bb0\u5f55\u5907\u6ce8",
        "\u5df2\u7ecf\u5907\u6ce8",
    ),
    "waiting_effective": (
        "\u7b49\u5f85\u751f\u6548",
        "\u6b21\u6708\u751f\u6548",
        "\u751f\u6548\u540e",
        "\u7cfb\u7edf\u751f\u6548",
        "\u6b21\u65e5\u751f\u6548",
        "\u4ee5\u751f\u6548\u65f6\u95f4\u4e3a\u51c6",
    ),
}
