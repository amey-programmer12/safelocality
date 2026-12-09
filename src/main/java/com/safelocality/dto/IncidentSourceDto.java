package com.safelocality.dto;

import java.time.LocalDate;

public record IncidentSourceDto(
        Long id,
        String publisher,
        String headline,
        String sourceUrl,
        LocalDate publishedDate
) {
}
