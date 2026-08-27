package com.tao.controller;

import com.tao.dto.ApiResponse;
import com.tao.dto.QcRequest;
import com.tao.service.QcService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/qc")
@RequiredArgsConstructor
public class QcController {
    private final QcService qcService;

    @PostMapping("/new")
    public ApiResponse<String> submitQc(@Valid @RequestBody QcRequest request) {
        qcService.processAsync(request);
        return ApiResponse.success(request.getQcId());
    }
}
