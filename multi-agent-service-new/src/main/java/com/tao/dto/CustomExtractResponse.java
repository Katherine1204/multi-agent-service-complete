package com.tao.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.Data;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class CustomExtractResponse {

    private Integer code;
    private String message;
    private JsonNode data;
    private String model;
    private Long latencyMs;
}
