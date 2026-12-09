package com.safelocality.dto;

public record ReviewRequest(
        Long localityId,
        String issueType,
        String timeWindow,
        String commentText
) {
}
