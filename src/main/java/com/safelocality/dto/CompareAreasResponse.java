package com.safelocality.dto;

import java.util.Map;

public record CompareAreasResponse(
        AreaSearchResponse areaA,
        AreaSearchResponse areaB,
        Map<String, Object> comparisonSummary
) {
}
