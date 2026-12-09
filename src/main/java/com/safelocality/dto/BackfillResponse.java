package com.safelocality.dto;

public record BackfillResponse(
        String area,
        String city,
        int monthsRequested,
        int articlesFetched,
        int articlesPassedVerification,
        int incidentsCreatedOrUpdated,
        int sourcesArchived,
        String message
) {
}
