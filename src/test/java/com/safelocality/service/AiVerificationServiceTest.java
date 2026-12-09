package com.safelocality.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

class AiVerificationServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final NewsVerificationService ruleService = new NewsVerificationService(new LocalityDictionary());
    private final AiVerificationService aiService = new AiVerificationService(objectMapper, ruleService);

    @Test
    void parsesStrictAiJsonResponseAndExtractsPoliceStationAndLocation() {
        String json = """
                {
                  "date": "2026-11-28",
                  "crimeType": "SNATCHING",
                  "exactLocation": "Near 10 Number Market, Arera Colony",
                  "policeStation": "Habibganj Police Station",
                  "isActualCrime": true,
                  "matchesTargetCityAndArea": true,
                  "shortSummary": "Two bike-borne men snatched a woman's gold chain near 10 Number Market."
                }
                """;

        var result = aiService.parseAiJson(
                json, LocalDate.of(2026, 11, 29), "Arera Colony", "THEFT", "Habibganj", "GROQ_AI");
        assertNotNull(result);
        assertTrue(result.accepted());
        assertEquals(LocalDate.of(2026, 11, 28), result.date());
        assertEquals("SNATCHING", result.crimeType());
        assertEquals("Near 10 Number Market, Arera Colony", result.exactLocation());
        assertEquals("Habibganj Police Station", result.policeStation());
        assertEquals("GROQ_AI", result.verificationEngine());
    }

    @Test
    void rejectsNonCrimeOrGeoMismatchFromAiJson() {
        String nonCrimeJson = """
                {
                  "date": "2026-11-28",
                  "crimeType": "OTHER",
                  "exactLocation": "Bhopal",
                  "policeStation": "",
                  "isActualCrime": false,
                  "matchesTargetCityAndArea": true,
                  "shortSummary": "Civic cleanliness survey held."
                }
                """;

        var rejected = aiService.parseAiJson(
                nonCrimeJson, LocalDate.now(), "Arera Colony", "THEFT", "Habibganj", "GEMINI_AI");
        assertNotNull(rejected);
        assertFalse(rejected.accepted());
    }

    @Test
    void fallsBackToDeterministicExtractionWhenAiDisabledOrUnkeyed() {
        var res = aiService.verifyAndExtract(
                "Bike theft near Indrapuri C Sector in Bhopal",
                "Motorcycle stolen outside coaching center in Indrapuri, Bhopal.",
                LocalDate.of(2026, 11, 25),
                "Indrapuri C Sector",
                "Indrapuri",
                "Bhopal",
                "Piplani Police Station",
                false
        );
        assertTrue(res.accepted());
        assertEquals("THEFT", res.crimeType());
        assertEquals("Piplani Police Station", res.policeStation());
        assertEquals("DETERMINISTIC_FALLBACK", res.verificationEngine());
    }
}
