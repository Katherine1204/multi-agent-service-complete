package com.tao.service.impl;

import com.tao.service.api.ProblemResolver;
import com.tao.tools.ProblemResolvedTool;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class LlmProblemResolver implements ProblemResolver {

    private final ProblemResolvedTool problemResolvedTool;

    @Override
    public String resolve(String info, String validAnswersJson) {
        return problemResolvedTool.validateResolved(info, validAnswersJson);
    }
}
