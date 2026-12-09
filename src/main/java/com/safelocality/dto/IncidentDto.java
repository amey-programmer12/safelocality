package com.safelocality.dto;

import java.time.LocalDate;
import java.util.List;

public record IncidentDto(
        Long id,
        Long localityId,
        String localityName,
        String crimeType,
        LocalDate incidentDate,
        String exactLocation,
        String policeStation,
        String summary,
        String sourceType,
        String primaryHeadline,
        Integer corroborationCount,
        String verificationStatus,
        String verificationLabel,
        boolean disputed,
        long disputeCount,
        double distanceKm,
        double latitude,
        double longitude,
        List<IncidentSourceDto> sources
) {
}
