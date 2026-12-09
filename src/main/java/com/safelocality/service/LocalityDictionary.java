package com.safelocality.service;

import org.springframework.stereotype.Component;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bilingual English <-> Hindi dictionary, crime keyword classifier,
 * non-crime filter, and sub-sector parent resolver for Indian cities.
 */
@Component
public class LocalityDictionary {

    private static final Map<String, List<String>> CITY_ALIASES = new LinkedHashMap<>();
    private static final Map<String, List<String>> LOCALITY_ALIASES = new LinkedHashMap<>();

    private static final List<String> NON_CRIME_KEYWORDS = List.of(
            "survey", "सर्वे", "awareness", "जागरूकता", "movie", "फिल्म", "cinema",
            "serial", "सीरियल", "web series", "वेब सीरीज", "trailer", "review",
            "horoscope", "rashifal", "राशिफल", "weather", "मौसम", "monsoon",
            "cricket", "match", "ipl", "exam", "परीक्षा", "admission", "recruitment",
            "भर्ती", "vacancy", "tender", "inauguration", "उद्घाटन", "festival",
            "recipe", "stock market", "nifty", "sensex", "advertisement", "विज्ञापन"
    );

    private static final List<String> MURDER_KEYWORDS = List.of(
            "murder", "killed", "homicide", "shot dead", "stabbed to death", "strangled",
            "हत्या", "कत्ल", "मर्डर", "मौत के घाट", "गोली मारकर हत्या"
    );

    private static final List<String> ROBBERY_KEYWORDS = List.of(
            "robbery", "robbed", "loot", "looted", "dacoity", "heist", "gunpoint", "knifepoint",
            "लूट", "डकैती", "लूटपाट", "बंदूक की नोक"
    );

    private static final List<String> SNATCHING_KEYWORDS = List.of(
            "snatching", "snatched", "chain snatching", "mobile snatching", "bag snatching", "purse snatching",
            "झपटमारी", "चेन स्नेचिंग", "चेन झपटी", "मोबाइल झपटा", "पर्स छीना", "छीनकर फरार"
    );

    private static final List<String> ASSAULT_KEYWORDS = List.of(
            "assault", "attacked", "beaten", "harassment", "molestation", "eve teasing", "gundagardi",
            "firing", "stabbed", "knife attack", "clash", "brawl", "extortion", "threat",
            "मारपीट", "हमला", "चाकूबाजी", "छेड़छाड़", "गुंडागर्दी", "फायरिंग", "रंगदारी", "धमकी", "बदमाशी"
    );

    private static final List<String> THEFT_KEYWORDS = List.of(
            "theft", "stolen", "burglary", "break-in", "housebreaking", "bike theft", "car theft",
            "pickpocket", "shoplifting", "steal",
            "चोरी", "नकबजनी", "वाहन चोरी", "बाइक चोरी", "सेंधमारी", "जेबकतरी"
    );

    private static final Pattern SECTOR_SUFFIX_PATTERN = Pattern.compile(
            "^(.*?)\\s+(?:sector|sec|block|phase|pocket|zone|part)[-\\s]*[a-z0-9]+$",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern SECTOR_PREFIX_PATTERN = Pattern.compile(
            "^(?:sector|sec|block|phase)[-\\s]*[a-z0-9]+\\s+(?:of\\s+)?(.+)$",
            Pattern.CASE_INSENSITIVE
    );

    static {
        CITY_ALIASES.put("bhopal", List.of("bhopal", "भोपाल"));
        CITY_ALIASES.put("indore", List.of("indore", "इंदौर"));
        CITY_ALIASES.put("jabalpur", List.of("jabalpur", "जबलपुर"));
        CITY_ALIASES.put("gwalior", List.of("gwalior", "ग्वालियर"));
        CITY_ALIASES.put("ujjain", List.of("ujjain", "उज्जैन"));
        CITY_ALIASES.put("delhi", List.of("delhi", "new delhi", "दिल्ली", "नई दिल्ली"));
        CITY_ALIASES.put("dehradun", List.of("dehradun", "देहरादून"));
        CITY_ALIASES.put("ranchi", List.of("ranchi", "रांची"));
        CITY_ALIASES.put("jaipur", List.of("jaipur", "जयपुर"));
        CITY_ALIASES.put("lucknow", List.of("lucknow", "लखनऊ"));
        CITY_ALIASES.put("mumbai", List.of("mumbai", "मुंबई"));
        CITY_ALIASES.put("patna", List.of("patna", "पटना"));
        CITY_ALIASES.put("pune", List.of("pune", "पुणे"));
        CITY_ALIASES.put("nagpur", List.of("nagpur", "नागपुर"));
        CITY_ALIASES.put("raipur", List.of("raipur", "रायपुर"));

        LOCALITY_ALIASES.put("indrapuri", List.of("indrapuri", "इंद्रपुरी", "इन्द्रपुरी"));
        LOCALITY_ALIASES.put("arera colony", List.of("arera colony", "arera", "अरेरा कॉलोनी", "अरेरा"));
        LOCALITY_ALIASES.put("patel nagar", List.of("patel nagar", "पटेल नगर"));
        LOCALITY_ALIASES.put("mp nagar", List.of("mp nagar", "m.p. nagar", "maharana pratap nagar", "एमपी नगर", "महाराणा प्रताप नगर"));
        LOCALITY_ALIASES.put("kolar", List.of("kolar", "kolar road", "कोलार", "कोलार रोड"));
        LOCALITY_ALIASES.put("shahpura", List.of("shahpura", "शाहपुरा"));
        LOCALITY_ALIASES.put("habibganj", List.of("habibganj", "rani kamalapati", "हबीबगंज", "रानी कमलापति"));
        LOCALITY_ALIASES.put("bairagarh", List.of("bairagarh", "sant hirdaram nagar", "बैरागढ़", "संत हिरदाराम नगर"));
        LOCALITY_ALIASES.put("jahangirabad", List.of("jahangirabad", "जहांगीराबाद"));
        LOCALITY_ALIASES.put("ayodhya nagar", List.of("ayodhya nagar", "अयोध्या नगर"));
        LOCALITY_ALIASES.put("awadhpuri", List.of("awadhpuri", "अवधपुरी"));
        LOCALITY_ALIASES.put("ashoka garden", List.of("ashoka garden", "अशोका गार्डन"));
        LOCALITY_ALIASES.put("govindpura", List.of("govindpura", "गोविंदपुरा"));
        LOCALITY_ALIASES.put("tt nagar", List.of("tt nagar", "t.t. nagar", "टीटी नगर"));
        LOCALITY_ALIASES.put("new market", List.of("new market", "न्यू मार्केट"));
        LOCALITY_ALIASES.put("bittan market", List.of("bittan market", "बिट्टन मार्केट"));
        LOCALITY_ALIASES.put("chuna bhatti", List.of("chuna bhatti", "चूना भट्टी"));
        LOCALITY_ALIASES.put("bagsewaniya", List.of("bagsewaniya", "bagmugaliya", "बागसेवनिया"));
        LOCALITY_ALIASES.put("misrod", List.of("misrod", "मिसरोद"));
        LOCALITY_ALIASES.put("piplani", List.of("piplani", "पिपलानी"));
        LOCALITY_ALIASES.put("anand nagar", List.of("anand nagar", "आनंद नगर"));
        LOCALITY_ALIASES.put("bhel", List.of("bhel", "bhel township", "भेल"));
        LOCALITY_ALIASES.put("kamla nagar", List.of("kamla nagar", "कमला नगर"));
        LOCALITY_ALIASES.put("shyamla hills", List.of("shyamla hills", "श्यामला हिल्स"));
        LOCALITY_ALIASES.put("vijay nagar", List.of("vijay nagar", "विजय नगर"));
        LOCALITY_ALIASES.put("palasia", List.of("palasia", "new palasia", "पलासिया"));
        LOCALITY_ALIASES.put("bhawarkuan", List.of("bhawarkuan", "bhawarkua", "भंवरकुआं"));
        LOCALITY_ALIASES.put("rajwada", List.of("rajwada", "राजवाड़ा"));
    }

    public List<String> getCityTerms(String city) {
        if (city == null || city.isBlank()) {
            return List.of();
        }
        String norm = normalize(city);
        for (Map.Entry<String, List<String>> entry : CITY_ALIASES.entrySet()) {
            if (norm.contains(entry.getKey()) || entry.getValue().stream().anyMatch(norm::contains)) {
                return entry.getValue();
            }
        }
        return List.of(city.trim());
    }

    public List<String> getCompetingCities(String targetCity) {
        String targetNorm = normalize(targetCity);
        List<String> competing = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : CITY_ALIASES.entrySet()) {
            boolean isTarget = targetNorm.contains(entry.getKey())
                    || entry.getValue().stream().anyMatch(targetNorm::contains);
            if (!isTarget) {
                competing.addAll(entry.getValue());
            }
        }
        return competing;
    }

    public List<String> getLocalityTerms(String localityName, String parentArea) {
        LinkedHashSet<String> terms = new LinkedHashSet<>();
        addLocalityAliases(terms, localityName);
        if (parentArea != null && !parentArea.isBlank()) {
            addLocalityAliases(terms, parentArea);
        }
        return new ArrayList<>(terms);
    }

    public List<String> getExactLocalityTerms(String localityName) {
        LinkedHashSet<String> terms = new LinkedHashSet<>();
        addLocalityAliases(terms, localityName);
        return new ArrayList<>(terms);
    }

    private void addLocalityAliases(Set<String> terms, String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return;
        }
        String cleaned = rawName.trim();
        terms.add(cleaned);
        String norm = normalize(cleaned);

        // Also handle sub-sector pattern like "Indrapuri C Sector" -> "Indrapuri Sector C"
        if (norm.matches(".*\\b[a-z]\\s+sector\\b.*")) {
            terms.add(norm.replaceAll("\\b([a-z])\\s+sector\\b", "sector $1"));
        } else if (norm.matches(".*\\bsector\\s+[a-z]\\b.*")) {
            terms.add(norm.replaceAll("\\bsector\\s+([a-z])\\b", "$1 sector"));
        }

        for (Map.Entry<String, List<String>> entry : LOCALITY_ALIASES.entrySet()) {
            if (norm.equals(entry.getKey()) || norm.contains(entry.getKey())) {
                // Only add base aliases if cleaned doesn't have an extra sector token, OR add Hindi base for query building
                if (norm.equals(entry.getKey())) {
                    terms.addAll(entry.getValue());
                } else {
                    for (String alias : entry.getValue()) {
                        if (!alias.equalsIgnoreCase(entry.getKey())) {
                            terms.add(alias);
                        }
                    }
                }
            }
        }
    }

    public String getPrimaryHindiTerm(String areaOrCity) {
        if (areaOrCity == null || areaOrCity.isBlank()) {
            return "";
        }
        String norm = normalize(areaOrCity);
        for (Map.Entry<String, List<String>> entry : LOCALITY_ALIASES.entrySet()) {
            if (norm.contains(entry.getKey())) {
                return entry.getValue().stream()
                        .filter(this::containsDevanagari)
                        .findFirst()
                        .orElse("");
            }
        }
        for (Map.Entry<String, List<String>> entry : CITY_ALIASES.entrySet()) {
            if (norm.contains(entry.getKey())) {
                return entry.getValue().stream()
                        .filter(this::containsDevanagari)
                        .findFirst()
                        .orElse("");
            }
        }
        return "";
    }

    /**
     * Extracts parent colony for sub-sectors (e.g., "Indrapuri C Sector" -> "Indrapuri",
     * "Sector C Indrapuri" -> "Indrapuri", "Arera Colony E-7" -> "Arera Colony").
     */
    public String extractParentArea(String localityName) {
        if (localityName == null || localityName.isBlank()) {
            return null;
        }
        String trimmed = localityName.trim();

        // Pattern: "Indrapuri C Sector" or "Indrapuri Sector-C"
        Matcher subSector = Pattern.compile("^(.*?)\\s+[A-Z0-9]{1,3}\\s+(?:Sector|Block|Phase)$", Pattern.CASE_INSENSITIVE)
                .matcher(trimmed);
        if (subSector.matches()) {
            return subSector.group(1).trim();
        }

        Matcher suffix = SECTOR_SUFFIX_PATTERN.matcher(trimmed);
        if (suffix.matches()) {
            String candidate = suffix.group(1).trim();
            if (candidate.length() >= 3) {
                return candidate;
            }
        }

        Matcher prefix = SECTOR_PREFIX_PATTERN.matcher(trimmed);
        if (prefix.matches()) {
            String candidate = prefix.group(1).trim();
            if (candidate.length() >= 3) {
                return candidate;
            }
        }

        // Pattern: "Arera Colony E-7" or "MP Nagar Zone 2"
        Matcher trailingCode = Pattern.compile("^(.*?)\\s+(?:[A-Z]-?\\d+|Zone\\s*[-]?\\d+)$", Pattern.CASE_INSENSITIVE)
                .matcher(trimmed);
        if (trailingCode.matches()) {
            return trailingCode.group(1).trim();
        }

        return null;
    }

    public boolean containsNonCrimeKeyword(String text) {
        String norm = normalize(text);
        return NON_CRIME_KEYWORDS.stream().anyMatch(kw -> containsPhrase(norm, kw));
    }

    public Optional<String> classifyCrimeType(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        String norm = normalize(text);
        if (MURDER_KEYWORDS.stream().anyMatch(kw -> containsPhrase(norm, kw))) {
            return Optional.of("MURDER");
        }
        if (ROBBERY_KEYWORDS.stream().anyMatch(kw -> containsPhrase(norm, kw))) {
            return Optional.of("ROBBERY");
        }
        if (SNATCHING_KEYWORDS.stream().anyMatch(kw -> containsPhrase(norm, kw))) {
            return Optional.of("SNATCHING");
        }
        if (ASSAULT_KEYWORDS.stream().anyMatch(kw -> containsPhrase(norm, kw))) {
            return Optional.of("ASSAULT");
        }
        if (THEFT_KEYWORDS.stream().anyMatch(kw -> containsPhrase(norm, kw))) {
            return Optional.of("THEFT");
        }
        return Optional.empty();
    }

    public boolean containsAnyTerm(String text, List<String> terms) {
        String norm = normalize(text);
        return terms.stream().anyMatch(term -> containsPhrase(norm, normalize(term)));
    }

    private boolean containsPhrase(String text, String phrase) {
        if (phrase == null || phrase.isBlank()) {
            return false;
        }
        if (containsDevanagari(phrase)) {
            return text.contains(phrase);
        }
        Pattern p = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(phrase) + "(?![\\p{L}\\p{N}])");
        return p.matcher(text).find();
    }

    private boolean containsDevanagari(String s) {
        return s.codePoints().anyMatch(cp -> cp >= 0x0900 && cp <= 0x097F);
    }

    public String normalize(String input) {
        if (input == null) {
            return "";
        }
        return input.toLowerCase(Locale.ROOT)
                .replaceAll("<[^>]+>", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }
}
