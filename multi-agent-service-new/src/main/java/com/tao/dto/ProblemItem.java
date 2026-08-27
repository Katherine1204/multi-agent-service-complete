package com.tao.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ProblemItem {

    @JsonProperty("问题")
    private String problem;

    @JsonProperty("原文摘要")
    private String rawSummary;

    @JsonProperty("解释")
    private String explain;
}
