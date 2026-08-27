package com.tao.agent;

import com.tao.rag.ServiceAppRagCustomAdvisorFactory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class SingleProblemClassifyWithRagAgent {

    @Qualifier("classifyChatClient")
    private final ChatClient classifyChatClient;

    private final VectorStore serviceAppVectorStore;

    public String classifySingleProblemWithRag(String info, String oneProblemJson) {
        String prompt = String.format("""
            你是一个电信公司的客服总管，你将对一段客服与客户对话录音进行分析。
            你的主要任务是：根据对话内容，以及已经分析好的客户在对话中提出的问题，使用你掌握的"客户异议分类"知识，对该问题进行精准归类，精准输出每个问题对应的大类和小类编号与名称并从 <info> 中寻找与该问题对应的客服回答。
            
            其中：
            - 对话文本放在 <info></info> 标签中；
            - 客户已分析好的问题放在 <problem></problem> 标签中；
            - 客户异议分类知识会通过 RAG 检索注入到对话中。
        
            <info>
            %s
            </info>
        
            <problem>
            %s
            </problem>
        
            输出要求：
            1）输出格式必须是一个 JSON 数组，例如：
            [
              {
                "针对的问题": "",
                "问题大类编号": "",
                "问题大类名称": "",
                "问题小类编号": "",
                "问题小类名称": "",
                "客服回答": "",
                "confidence": "low",
                "confidenceReason": "分类依据不足或存在歧义，请人工核对分类结果。",
                "原文摘要": "",
                "解释": ""
              }
            ]
            
            输出规则：
            1. "针对的问题"需与输入问题完全一致；
            2. 大类/小类编号与名称必须和知识库保持一致，直接复制知识库里的原文，不能截断或改写，尤其不要省略冒号后的说明；
            3. 若无异议则输出空数组 [];
            4. 若无匹配项则输出大类编号 "00"、大类名称 "新分类"；
            5. 严禁输出任何多余文字或解释、严禁输出思考/推理过程或 <think> 等标签，只能输出纯 JSON。  
            6. 从 <info> 中寻找与该问题对应的客服回复，尽量原样复制；找不到则填空字符串，严禁编造；
            7. "confidence" 只能输出 "high"、"medium" 或 "low"：
               - high：知识命中明确且唯一，分类依据充分；
               - medium：有分类依据，但存在相近候选或一定歧义；
               - low：证据不足、候选冲突，或只能归入新分类；
            8. 必须输出 "confidenceReason"：
               - 当 "confidence" 为 "low" 时，必须用一句简短、可核验的话说明低置信度原因，例如未检索到匹配知识、存在多个相近候选或分类依据不足；
               - 当 "confidence" 为 "high" 或 "medium" 时，必须输出空字符串；
               - 只输出审核所需的结论性依据，严禁输出思考过程或推理链；
            9. 若输出大类编号 "00" 或小类编号 "000"，"confidence" 必须为 "low"，且 "confidenceReason" 必须说明未匹配到现有分类知识；
            10. 不要输出 "reviewStatus"，该字段由程序在结果合并后统一生成；
            """, info, oneProblemJson);

        var ragAdvisor = ServiceAppRagCustomAdvisorFactory
                .createLoveAppRagCustomAdvisor(serviceAppVectorStore, "active");

        String resultText = classifyChatClient
                .prompt()
                .advisors(ragAdvisor)
                .user(prompt)
                .call()
                .chatResponse()
                .getResult()
                .getOutput()
                .getText()
                .trim();

        log.info("单问题分类 Agent 原始输出: {}", resultText);
        return resultText;
    }
}
