package com.safelocality.service;

import com.safelocality.entity.Incident;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 3-Layer Verification Engine:
 * Layer 1: Geo-Mismatch & Non-Crime Filter (English/Hindi city+locality + fuzzy Indian spelling + headline-vs-body check)
 * Layer 2: Cross-Source Corroboration status
 * Layer 3: Local Resident Dispute exclusion & transparent Data Reliability Score (0-100)
 */
@Service
public class NewsVerificationService {

    private final LocalityDictionary dictionary;

    public NewsVerificationService(LocalityDictionary dictionary) {
        this.dictionary = dictionary;
    }

    public record VerificationResult(
            boolean accepted,
            String crimeType,
            String rejectionReason
    ) {
    }

    public record ReliabilityAssessment(
            int score,
            String breakdown
    ) {
    }

    public VerificationResult verifyLayer1(
            String headline,
            String body,
            String targetLocality,
            String parentArea,
            String targetCity
    ) {
        String safeHeadline = headline == null ? "" : headline;
        String safeBody = body == null ? "" : body;
        String fullText = (safeHeadline + " " + safeBody).trim();

        if (fullText.isBlank()) {
            return new VerificationResult(false, null, "Empty article content");
        }

        if (dictionary.containsNonCrimeKeyword(fullText)) {
            return new VerificationResult(false, null, "Filtered non-crime content (survey/awareness/entertainment/misc)");
        }

        Optional<String> crimeTypeOpt = dictionary.classifyCrimeType(fullText);
        if (crimeTypeOpt.isEmpty()) {
            return new VerificationResult(false, null, "No verifiable street/violent crime category detected");
        }

        List<String> cityTerms = dictionary.getCityTerms(targetCity);
        if (!dictionary.containsAnyTerm(fullText, cityTerms)) {
            return new VerificationResult(false, null, "Missing target city (" + targetCity + ") in article text");
        }

        List<String> localityTerms = dictionary.getLocalityTerms(targetLocality, parentArea);
        if (!dictionary.containsAnyTerm(fullText, localityTerms)
                && !containsFuzzyLocality(fullText, localityTerms)) {
            return new VerificationResult(false, null, "Missing target locality (" + targetLocality + ") in article text");
        }

        List<String> competingCities = dictionary.getCompetingCities(targetCity);
        boolean headlineHasTargetCity = dictionary.containsAnyTerm(safeHeadline, cityTerms);
        boolean headlineHasCompetingCity = dictionary.containsAnyTerm(safeHeadline, competingCities);
        if (headlineHasCompetingCity && !headlineHasTargetCity) {
            return new VerificationResult(false, null, "Headline-vs-body city mismatch (competing city in headline)");
        }

        String normFull = dictionary.normalize(fullText);
        for (String locTerm : localityTerms) {
            String normLoc = dictionary.normalize(locTerm);
            for (String compCity : competingCities) {
                String normComp = dictionary.normalize(compCity);
                Pattern adjacentHomonym = Pattern.compile(
                        "(?:" + Pattern.quote(normLoc) + "\\W{1,12}" + Pattern.quote(normComp)
                                + "|" + Pattern.quote(normComp) + "\\W{1,12}" + Pattern.quote(normLoc) + ")"
                );
                if (adjacentHomonym.matcher(normFull).find()) {
                    return new VerificationResult(false, null, "Homonym city leak detected (" + locTerm + " / " + compCity + ")");
                }
            }
        }

        return new VerificationResult(true, crimeTypeOpt.get(), null);
    }

    private boolean containsFuzzyLocality(String fullText, List<String> localityTerms) {
        String lowerText = fullText.toLowerCase(Locale.ROOT);
        String[] textWords = lowerText.split("[^a-z0-9]+");

        for (String term : localityTerms) {
            if (term == null) continue;
            String cleanTerm = term.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ]", "").trim();
            if (cleanTerm.length() < 5) continue;

            String[] termWords = cleanTerm.split("\\s+");
            int maxDist = cleanTerm.length() >= 8 ? 2 : 1;

            if (termWords.length == 1) {
                for (String w : textWords) {
                    if (w.length() >= 5 && levenshtein(w, cleanTerm) <= maxDist) {
                        return true;
                    }
                }
            } else {
                for (int i = 0; i <= textWords.length - termWords.length; i++) {
                    StringBuilder phrase = new StringBuilder();
                    for (int j = 0; j < termWords.length; j++) {
                        if (j > 0) phrase.append(' ');
                        phrase.append(textWords[i + j]);
                    }
                    if (levenshtein(phrase.toString(), cleanTerm) <= maxDist) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private int levenshtein(String a, String b) {
        int[][] dp = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) dp[i][0] = i;
        for (int j = 0; j <= b.length(); j++) dp[0][j] = j;
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = (a.charAt(i - 1) == b.charAt(j - 1)) ? 0 : 1;
                dp[i][j] = Math.min(Math.min(dp[i - 1][j] + 1, dp[i][j - 1] + 1), dp[i - 1][j - 1] + cost);
            }
        }
        return dp[a.length()][b.length()];
    }

    public String resolveVerificationStatus(int corroborationCount, long disputeCount) {
        if (disputeCount > 0) {
            return "DISPUTED_BY_LOCALS";
        }
        return corroborationCount >= 2 ? "CORROBORATED" : "SINGLE_SOURCE";
    }

    public String formatVerificationLabel(String verificationStatus) {
        if ("DISPUTED_BY_LOCALS".equalsIgnoreCase(verificationStatus)) {
            return "Disputed by Locals (Excluded from Risk)";
        }
        if ("CORROBORATED".equalsIgnoreCase(verificationStatus)) {
            return "Corroborated (Multiple Outlets)";
        }
        return "Single-Source (Unverified)";
    }

    public ReliabilityAssessment computeReliabilityScore(
            boolean hasExactPolygon,
            int safeHavensCount,
            List<Incident> tier1Incidents,
            List<Incident> tier2Incidents,
            int totalReviews
    ) {
        int score = 0;
        List<String> notes = new java.util.ArrayList<>();

        if (hasExactPolygon) {
            score += 20;
            notes.add("Exact OSM polygon (+20)");
        } else {
            score += 10;
            notes.add("Point-level locality marker (+10)");
        }

        if (safeHavensCount >= 3) {
            score += 15;
            notes.add("Overpass Police/Hospital data (+15)");
        } else if (safeHavensCount > 0) {
            score += 8;
            notes.add("Partial Overpass coverage (+8)");
        } else {
            notes.add("No Overpass emergency POIs returned (+0)");
        }

        List<Incident> combined = new java.util.ArrayList<>();
        combined.addAll(tier1Incidents);
        combined.addAll(tier2Incidents);

        long activeCount = combined.stream()
                .filter(i -> !"DISPUTED_BY_LOCALS".equalsIgnoreCase(i.getVerificationStatus()))
                .count();
        long corroboratedCount = combined.stream()
                .filter(i -> "CORROBORATED".equalsIgnoreCase(i.getVerificationStatus()))
                .count();
        long disputedCount = combined.stream()
                .filter(i -> "DISPUTED_BY_LOCALS".equalsIgnoreCase(i.getVerificationStatus()))
                .count();

        if (activeCount == 0) {
            score += 20;
            notes.add("0 archived crime news yet; baseline pipeline check (+20)");
        } else {
            double corroborationRatio = (double) corroboratedCount / activeCount;
            int newsScore = 18 + (int) Math.round(corroborationRatio * 27.0);
            score += Math.min(45, newsScore);
            notes.add(String.format(Locale.ROOT, "%d/%d multi-outlet corroborated (+%d)",
                    corroboratedCount, activeCount, Math.min(45, newsScore)));
        }

        if (totalReviews > 0) {
            int reviewPoints = Math.min(20, 6 + totalReviews * 3);
            score += reviewPoints;
            notes.add(totalReviews + " resident reviews (+" + reviewPoints + ")");
        } else {
            notes.add("0 resident reviews (+0)");
        }

        if (disputedCount > 0) {
            int penalty = (int) Math.min(25, disputedCount * 8);
            score -= penalty;
            notes.add(disputedCount + " local dispute(s) (-" + penalty + ")");
        }

        int clamped = Math.max(0, Math.min(100, score));
        return new ReliabilityAssessment(clamped, String.join(" | ", notes));
    }
}