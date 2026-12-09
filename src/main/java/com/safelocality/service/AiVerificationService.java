package com.safelocality.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Free-tier AI Structuring & Verification Layer (Groq / Gemini — Backend Only).
 * Extracts strict JSON:
 * { date, crimeType, exactLocation, policeStation, isActualCrime, matchesTargetCityAndArea, shortSummary }
 * Falls back seamlessly to deterministic Java verification & extraction when keys are unset or 429 quota is hit.
 */
@Service
public class AiVerificationService {

    private static final Logger log = LoggerFactory.getLogger(AiVerificationService.class);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);
    private static final Set<String> SUPPORTED_CRIME_TYPES = Set.of(
            "THEFT", "SNATCHING", "ROBBERY", "ASSAULT", "MURDER"
    );

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final NewsVerificationService ruleVerificationService;

    @Value("${safelocality.ai.groq-api-key:}")
    private String groqApiKey;

    @Value("${safelocality.ai.groq-model:llama-3.1-8b-instant}")
    private String groqModel;

    @Value("${safelocality.ai.gemini-api-key:}")
    private String geminiApiKey;

    @Value("${safelocality.ai.gemini-model:gemini-2.0-flash}")
    private String geminiModel;

    private volatile Instant aiCooldownUntil = Instant.EPOCH;

    public AiVerificationService(
            ObjectMapper objectMapper,
            NewsVerificationService ruleVerificationService
    ) {
        this.objectMapper = objectMapper;
        this.ruleVerificationService = ruleVerificationService;
        this.httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(REQUEST_TIMEOUT)
                .build();
    }

    public record StructuredIncidentExtraction(
            boolean accepted,
            LocalDate date,
            String crimeType,
            String exactLocation,
            String policeStation,
            String shortSummary,
            String verificationEngine,
            String rejectionReason
    ) {
    }

    /**
     * Verifies and structures a candidate article using deterministic Layer-1 pre-filtering
     * followed by optional Groq/Gemini JSON extraction (with automatic 429/error fallback).
     */
    public StructuredIncidentExtraction verifyAndExtract(
            String headline,
            String snippet,
            LocalDate fallbackDate,
            String targetLocality,
            String parentArea,
            String targetCity,
            String defaultPoliceStation,
            boolean allowAiCall
    ) {
        // Always run deterministic Layer-1 pre-filter first so non-crime / wrong-city noise wastes 0 AI quota
        NewsVerificationService.VerificationResult ruleRes = ruleVerificationService.verifyLayer1(
                headline, snippet, targetLocality, parentArea, targetCity);
        if (!ruleRes.accepted()) {
            return new StructuredIncidentExtraction(
                    false, fallbackDate, null, null, null, null, "RULE_FILTER", ruleRes.rejectionReason());
        }

        LocalDate safeDate = fallbackDate != null ? fallbackDate : LocalDate.now();
        String deterministicSummary = buildDeterministicSummary(headline, snippet);

        if (!allowAiCall || Instant.now().isBefore(aiCooldownUntil)) {
            return new StructuredIncidentExtraction(
                    true, safeDate, ruleRes.crimeType(), targetLocality, defaultPoliceStation,
                    deterministicSummary, "DETERMINISTIC_FALLBACK", null
            );
        }

        if (groqApiKey != null && !groqApiKey.isBlank()) {
            StructuredIncidentExtraction groqRes = callGroqJsonExtractor(
                    headline, snippet, safeDate, targetLocality, targetCity, ruleRes.crimeType(), defaultPoliceStation);
            if (groqRes != null) {
                return groqRes;
            }
        }

        if (geminiApiKey != null && !geminiApiKey.isBlank()) {
            StructuredIncidentExtraction geminiRes = callGeminiJsonExtractor(
                    headline, snippet, safeDate, targetLocality, targetCity, ruleRes.crimeType(), defaultPoliceStation);
            if (geminiRes != null) {
                return geminiRes;
            }
        }

        return new StructuredIncidentExtraction(
                true, safeDate, ruleRes.crimeType(), targetLocality, defaultPoliceStation,
                deterministicSummary, "DETERMINISTIC_FALLBACK", null
        );
    }

    private StructuredIncidentExtraction callGroqJsonExtractor(
            String headline, String snippet, LocalDate fallbackDate,
            String targetLocality, String targetCity, String fallbackCrimeType, String defaultPoliceStation
    ) {
        try {
            Map<String, Object> body = Map.of(
                    "model", groqModel,
                    "temperature", 0.0,
                    "response_format", Map.of("type", "json_object"),
                    "messages", List.of(
                            Map.of("role", "system", "content", buildSystemPrompt()),
                            Map.of("role", "user", "content", buildUserPrompt(headline, snippet, fallbackDate, targetLocality, targetCity))
                    )
            );

            HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.groq.com/openai/v1/chat/completions"))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Authorization", "Bearer " + groqApiKey.trim())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 429 || resp.statusCode() == 401 || resp.statusCode() == 403) {
                log.warn("Groq API status {} hit; activating 60s deterministic fallback cooldown.", resp.statusCode());
                aiCooldownUntil = Instant.now().plusSeconds(60);
                return null;
            }
            if (resp.statusCode() != 200) {
                log.warn("Groq API returned status {}; falling back to deterministic extractor.", resp.statusCode());
                return null;
            }

            String jsonText = objectMapper.readTree(resp.body())
                    .path("choices").path(0).path("message").path("content").asText("");
            return parseAiJson(jsonText, fallbackDate, targetLocality, fallbackCrimeType, defaultPoliceStation, "GROQ_AI");
        } catch (Exception e) {
            log.warn("Groq extraction error, using deterministic fallback: {}", e.getMessage());
            return null;
        }
    }

    private StructuredIncidentExtraction callGeminiJsonExtractor(
            String headline, String snippet, LocalDate fallbackDate,
            String targetLocality, String targetCity, String fallbackCrimeType, String defaultPoliceStation
    ) {
        try {
            String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                    + URLEncoder.encode(geminiModel, StandardCharsets.UTF_8)
                    + ":generateContent?key="
                    + URLEncoder.encode(geminiApiKey.trim(), StandardCharsets.UTF_8);

            Map<String, Object> body = Map.of(
                    "contents", List.of(Map.of("parts", List.of(Map.of(
                            "text", buildSystemPrompt() + "\n\n" + buildUserPrompt(headline, snippet, fallbackDate, targetLocality, targetCity)
                    )))),
                    "generationConfig", Map.of(
                            "temperature", 0.0,
                            "responseMimeType", "application/json"
                    )
            );

            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 429 || resp.statusCode() == 401 || resp.statusCode() == 403) {
                log.warn("Gemini API status {} hit; activating 60s deterministic fallback cooldown.", resp.statusCode());
                aiCooldownUntil = Instant.now().plusSeconds(60);
                return null;
            }
            if (resp.statusCode() != 200) {
                log.warn("Gemini API returned status {}; falling back to deterministic extractor.", resp.statusCode());
                return null;
            }

            String jsonText = objectMapper.readTree(resp.body())
                    .path("candidates").path(0).path("content").path("parts").path(0).path("text").asText("");
            return parseAiJson(jsonText, fallbackDate, targetLocality, fallbackCrimeType, defaultPoliceStation, "GEMINI_AI");
        } catch (Exception e) {
            log.warn("Gemini extraction error, using deterministic fallback: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Parses strict JSON output from Groq/Gemini. Package-private for unit testing.
     */
    StructuredIncidentExtraction parseAiJson(
            String rawJson,
            LocalDate fallbackDate,
            String targetLocality,
            String fallbackCrimeType,
            String defaultPoliceStation,
            String engineName
    ) {
        try {
            if (rawJson == null || rawJson.isBlank()) {
                return null;
            }
            String cleaned = rawJson.trim();
            if (cleaned.startsWith("```")) {
                cleaned = cleaned.replaceAll("^```(?:json)?\\s*", "").replaceAll("\\s*```$", "").trim();
            }
            JsonNode node = objectMapper.readTree(cleaned);

            boolean isActualCrime = node.path("isActualCrime").asBoolean(true);
            boolean matchesTarget = node.path("matchesTargetCityAndArea").asBoolean(true);
            if (!isActualCrime || !matchesTarget) {
                return new StructuredIncidentExtraction(
                        false, fallbackDate, null, null, null, null, engineName,
                        !isActualCrime ? "AI rejected non-crime article" : "AI rejected geo/city mismatch"
                );
            }

            String aiCrimeType = node.path("crimeType").asText("").trim().toUpperCase(Locale.ROOT);
            String finalCrimeType = SUPPORTED_CRIME_TYPES.contains(aiCrimeType) ? aiCrimeType : fallbackCrimeType;

            LocalDate parsedDate = fallbackDate;
            String dateStr = node.path("date").asText("").trim();
            if (dateStr.matches("\\d{4}-\\d{2}-\\d{2}")) {
                try {
                    parsedDate = LocalDate.parse(dateStr);
                } catch (Exception ignored) {
                }
            }

            String exactLocation = truncate(
                    firstNonBlank(node.path("exactLocation").asText(""), targetLocality), 200);
            String policeStation = truncate(
                    firstNonBlank(node.path("policeStation").asText(""), defaultPoliceStation), 150);
            String shortSummary = truncate(
                    firstNonBlank(node.path("shortSummary").asText(""), ""), 500);

            return new StructuredIncidentExtraction(
                    true, parsedDate, finalCrimeType, exactLocation, policeStation, shortSummary, engineName, null
            );
        } catch (Exception e) {
            log.debug("Failed to parse AI JSON response: {}", e.getMessage());
            return null;
        }
    }

    private String buildSystemPrompt() {
        return "You are a strict Indian civic crime-news verification parser. "
                + "Return ONLY valid JSON with keys: "
                + "date (YYYY-MM-DD), "
                + "crimeType (one of THEFT, SNATCHING, ROBBERY, ASSAULT, MURDER, OTHER), "
                + "exactLocation (specific street/sector/colony mentioned), "
                + "policeStation (specific Thana/police station if mentioned, else empty string), "
                + "isActualCrime (boolean; false for surveys, awareness drives, movies, politics, sports), "
                + "matchesTargetCityAndArea (boolean; false if crime occurred in a different city or homonym locality), "
                + "shortSummary (1 concise factual English sentence <= 220 chars).";
    }

    private String buildUserPrompt(
            String headline, String snippet, LocalDate fallbackDate, String targetLocality, String targetCity) {
        return String.format(Locale.ROOT,
                "Target Locality: %s\nTarget City: %s\nPublished Date: %s\nHeadline: %s\nSnippet: %s",
                targetLocality, targetCity, fallbackDate,
                headline == null ? "" : headline,
                snippet == null ? "" : snippet
        );
    }

    private String buildDeterministicSummary(String headline, String snippet) {
        String base = (snippet != null && snippet.length() > 25) ? snippet : headline;
        if (base == null) {
            return "";
        }
        String cleaned = base.replaceAll("\\s+", " ").trim();
        return truncate(cleaned, 240);
    }

    private String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a.trim();
        }
        return b == null ? "" : b.trim();
    }

    private String truncate(String val, int max) {
        if (val == null) {
            return null;
        }
        String t = val.trim();
        return t.length() <= max ? t : t.substring(0, max);
    }
}
