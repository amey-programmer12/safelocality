package com.safelocality.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record AreaSearchResponse(
        Long localityId,
        String name,
        String parentArea,
        String city,
        String state,
        double latitude,
        double longitude,
        String boundaryGeojson,
        boolean hasExactPolygon,
        int fallbackRadiusMeters,
        String policeStation,
        Instant lastFetchedAt,
        boolean cacheHit,
        int reliabilityScore,
        String reliabilityBreakdown,
        String riskLevel,
        String emptyStateMessage,
        Map<String, Long> categoryCounts,
        List<IncidentDto> tier1Incidents,
        List<IncidentDto> tier2NearbyIncidents,
        List<ReviewDto> tier1Reviews,
        List<ReviewDto> tier2Reviews,
        List<SafeHavenDto> safeHavens,
        String sourceHealthNote
) {
}
