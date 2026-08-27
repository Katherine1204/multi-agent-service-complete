package com.tao.dto;

import java.util.List;
import java.util.Map;

public record QcCallbackData(String qcId, String type, List<Map<String, Object>> newQcRespList) {
}
