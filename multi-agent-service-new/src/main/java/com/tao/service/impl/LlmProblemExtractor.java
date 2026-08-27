package com.tao.service.impl;

import com.tao.agent.ProblemExtractAgent;
import com.tao.service.api.ProblemExtractor;
import com.tao.service.normalize.ProblemExtractNormalizer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class LlmProblemExtractor implements ProblemExtractor {

    private final ProblemExtractAgent problemExtractAgent;
    private final ProblemExtractNormalizer problemExtractNormalizer;

    @Override
    public String extract(String info) {
        String raw = problemExtractAgent.extractProblem(info);
        return problemExtractNormalizer.normalize(raw);
    }
}
