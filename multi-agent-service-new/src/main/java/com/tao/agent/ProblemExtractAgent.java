package com.tao.agent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class ProblemExtractAgent {

    @Qualifier("problemExtractChatClient")
    private final ChatClient problemExtractChatClient;

    public String extractProblem(String info) {
        String prompt = String.format("""
            你是一个电信公司的客服总管，你将对一段客服与客户对话录音进行分析。你的主要任务是，精准分析该会话中2-3种最明显的客户提出的异议问题，并给出提出问题的原文语句内容和解释。
            =======================
            【客服与客户的录音】
            %s
            =======================

            你的任务：
            1、必须给出2-3个最明显的客户异议问题，并针对每一个问题给出对应的原文摘要和解释。
            2、无异议与其他异议互斥，有其他异议时，不能判断为无异议，没有其他异议时，则可判断为无异议。若客户没有提问，则直接判定为无问题。
            3、输出结果必须是一个合法的 JSON 对象，且顶层只有一个字段：`异议列表`。`异议列表` 的值是一个长度为 1–3 的 JSON 数组。数组中的每个元素是一个对象，包含字段：`问题`、`原文摘要`、`解释`。
            4、JSON 中必须全部使用半角英文标点（如逗号`,`和冒号`:`），不得使用中文全角标点。
            5、严禁使用 ```json 或任何 Markdown 代码块包裹输出，不能输出解释性文字，只能输出纯 JSON。

            =======================
            【严格输出格式，必须是 JSON 数组】
            [
              {
                "问题": "",
                "原文摘要": "",
                "解释": ""
              }
            ]
            =======================

            绝对禁止输出注释、额外说明、自然语言，只能输出纯 JSON。
            """, info);

        String resultText = problemExtractChatClient.prompt()
                .user(prompt)
                .call()
                .chatResponse()
                .getResult()
                .getOutput()
                .getText()
                .trim();

        log.info("问题提取problemExtractAgent 原始输出: {}", resultText);
        return resultText;
    }
}
