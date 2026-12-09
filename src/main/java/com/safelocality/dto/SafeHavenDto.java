package com.safelocality.dto;

public record SafeHavenDto(
        String name,
        String type,
        double latitude,
        double longitude,
        double distanceKm,
        String address,
        String phone
) {
}
