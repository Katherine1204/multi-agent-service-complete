package com.tao.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class QcRequest {
    @NotBlank
    private String qcId;

    @NotBlank
    private String qcContent;

    @NotBlank
    private String callbackUrl;

    @NotBlank
    private String type;
}
