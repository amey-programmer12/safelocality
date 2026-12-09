package com.safelocality.dto;

import java.time.Instant;

public record ReviewDto(
        Long id,
        Long localityId,
        String localityName,
        String issueType,
        String timeWindow,
        String commentText,
        Integer helpfulVotes,
        Integer improvedFlags,
        Instant createdAt
) {
}
