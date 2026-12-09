package com.safelocality.dto;

public record AutocompleteSuggestionDto(
        String label,
        String name,
        String parentArea,
        String city,
        String state,
        double latitude,
        double longitude,
        String osmType,
        String osmId,
        String sourceProvider
) {
}
