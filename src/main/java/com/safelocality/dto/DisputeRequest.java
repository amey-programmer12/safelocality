package com.safelocality.dto;

public record DisputeRequest(
        String reason,
        String details
) {
}
