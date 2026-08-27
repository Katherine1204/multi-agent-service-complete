package com.tao.service.impl;

import com.tao.service.api.AnswerValidator;
import com.tao.tools.InvalidAnswerValidatorTool;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class LlmAnswerValidator implements AnswerValidator {

    private final InvalidAnswerValidatorTool invalidAnswerValidatorTool;

    @Override
    public String validate(String info, String ragClassifyResult) {
        return invalidAnswerValidatorTool.validateBatch(info, ragClassifyResult);
    }
}
