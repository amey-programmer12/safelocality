package com.safelocality.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.safelocality.dto.AutocompleteSuggestionDto;
import com.safelocality.dto.SafeHavenDto;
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
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Handles Google-Maps-grade Indian address autocomplete (Geoapify / Photon OSM),
 * exact GeoJSON polygon retrieval via OpenStreetMap Nominatim (polygon_geojson=1 & /lookup),
 * live Overpass safe-haven queries (Police Stations & Hospitals), and Haversine spatial math.
 */
@Service
public class GeospatialService {

    private static final Logger log = LoggerFactory.getLogger(GeospatialService.class);
    private static final double BHOPAL_LAT = 23.2599;
    private static final double BHOPAL_LNG = 77.4126;
    private static final Map<String, double[]> INDIAN_CITY_BIAS = Map.ofEntries(
            Map.entry("bhopal", new double[]{23.2599, 77.4126}),
            Map.entry("indore", new double[]{22.7196, 75.8577}),
            Map.entry("jabalpur", new double[]{23.1815, 79.9864}),
            Map.entry("gwalior", new double[]{26.2183, 78.1828}),
            Map.entry("ujjain", new double[]{23.1765, 75.7885}),
            Map.entry("rewa", new double[]{24.5362, 81.3037}),
            Map.entry("sagar", new double[]{23.8388, 78.7378}),
            Map.entry("delhi", new double[]{28.6139, 77.2090}),
            Map.entry("mumbai", new double[]{19.0760, 72.8777}),
            Map.entry("pune", new double[]{18.5204, 73.8567}),
            Map.entry("jaipur", new double[]{26.9124, 75.7873}),
            Map.entry("lucknow", new double[]{26.8467, 80.9462}),
            Map.entry("nagpur", new double[]{21.1458, 79.0882}),
            Map.entry("raipur", new double[]{21.2514, 81.6296}),
            Map.entry("bengaluru", new double[]{12.9716, 77.5946}),
            Map.entry("hyderabad", new double[]{17.3850, 78.4867})
    );
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);
    private static final long NOMINATIM_MIN_INTERVAL_MS = 1100L;

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final LocalityDictionary dictionary;
    private final Map<String, JsonNode> nominatimCache = new ConcurrentHashMap<>();
    private final Object nominatimRateLock = new Object();
    private long lastNominatimCallMs = 0L;

    @Value("${safelocality.geoapify.api-key:}")
    private String geoapifyApiKey;

    @Value("${safelocality.nominatim.user-agent:SafeLocalityCivicApp/1.0}")
    private String nominatimUserAgent;

    public GeospatialService(ObjectMapper objectMapper, LocalityDictionary dictionary) {
        this.objectMapper = objectMapper;
        this.dictionary = dictionary;
        this.httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(REQUEST_TIMEOUT)
                .build();
    }

    public record GeocodedLocality(
            String name,
            String parentArea,
            String city,
            String state,
            double latitude,
            double longitude,
            String boundaryGeojson,
            boolean hasExactPolygon
    ) {
    }

    /**
     * Autocomplete filtered to India and biased to Bhopal (77.4126, 23.2599).
     * Uses Geoapify if API key is set, otherwise Komoot Photon (OSM-backed, zero Nominatim quota burn),
     * with Nominatim as secondary fallback.
     */
    public List<AutocompleteSuggestionDto> autocomplete(String query) {
        if (query == null || query.trim().length() < 2) {
            return List.of();
        }
        String trimmed = query.trim();

        if (geoapifyApiKey != null && !geoapifyApiKey.isBlank()) {
            List<AutocompleteSuggestionDto> geoapifyResults = fetchGeoapifyAutocomplete(trimmed);
            if (!geoapifyResults.isEmpty()) {
                return geoapifyResults;
            }
        }

        List<AutocompleteSuggestionDto> photonResults = fetchPhotonAutocomplete(trimmed);
        if (!photonResults.isEmpty()) {
            return photonResults;
        }
        return fetchNominatimAutocomplete(trimmed);
    }

    private double[] resolveCityBias(String query) {
        String norm = query == null ? "" : query.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, double[]> entry : INDIAN_CITY_BIAS.entrySet()) {
            if (norm.contains(entry.getKey())) {
                return entry.getValue();
            }
        }
        return new double[]{BHOPAL_LAT, BHOPAL_LNG};
    }

    private List<AutocompleteSuggestionDto> fetchGeoapifyAutocomplete(String query) {
        try {
            double[] bias = resolveCityBias(query);
            String url = String.format(Locale.ROOT,
                    "https://api.geoapify.com/v1/geocode/autocomplete?text=%s&filter=countrycode:in&bias=proximity:%.4f,%.4f&limit=7&apiKey=%s",
                    encode(query), bias[1], bias[0], encode(geoapifyApiKey));

            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(REQUEST_TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                return List.of();
            }

            JsonNode features = objectMapper.readTree(resp.body()).path("features");
            List<AutocompleteSuggestionDto> list = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (JsonNode feature : features) {
                JsonNode props = feature.path("properties");
                double lat = props.path("lat").asDouble(Double.NaN);
                double lon = props.path("lon").asDouble(Double.NaN);
                if (Double.isNaN(lat) || Double.isNaN(lon)) {
                    continue;
                }
                String resultType = props.path("result_type").asText("locality");
                String name = firstNonBlank(
                        props.path("neighbourhood").asText(""),
                        props.path("suburb").asText(""),
                        props.path("name").asText(""),
                        props.path("district").asText(""),
                        props.path("address_line1").asText("")
                );
                String city = firstNonBlank(
                        props.path("city").asText(""),
                        props.path("county").asText("").replace(" Tahsil", "").trim(),
                        props.path("state_district").asText("")
                );
                if (name.isBlank()) {
                    continue;
                }
                // Skip redundant city-only entries if the user typed a specific colony/sector
                if (name.equalsIgnoreCase(city) && query.trim().split("\\s+").length > 1 && !"city".equalsIgnoreCase(resultType)) {
                    continue;
                }
                // Prefer actual places over individual clinics/offices unless we have no places yet
                if ("amenity".equalsIgnoreCase(resultType) && !list.isEmpty()) {
                    continue;
                }
                String dedupKey = name.toLowerCase(Locale.ROOT) + "|" + city.toLowerCase(Locale.ROOT);
                if (!seen.add(dedupKey)) {
                    continue;
                }
                String state = props.path("state").asText("Madhya Pradesh");
                String label = props.path("formatted").asText(name + (city.isBlank() ? "" : ", " + city));
                String parent = dictionary.extractParentArea(name);
                list.add(new AutocompleteSuggestionDto(
                        label, name, parent, city, state, lat, lon,
                        resultType, null, "Geoapify"
                ));
            }
            return list;
        } catch (Exception e) {
            log.warn("Geoapify autocomplete failed, falling back to Photon/Nominatim: {}", e.getMessage());
            return List.of();
        }
    }

    private List<AutocompleteSuggestionDto> fetchPhotonAutocomplete(String query) {
        try {
            double[] bias = resolveCityBias(query);
            String url = String.format(Locale.ROOT,
                    "https://photon.komoot.io/api/?q=%s&lat=%.4f&lon=%.4f&limit=10",
                    encode(query), bias[0], bias[1]);

            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(REQUEST_TIMEOUT)
                    .header("User-Agent", nominatimUserAgent)
                    .header("Accept", "application/json")
                    .GET()
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                log.warn("Photon autocomplete returned HTTP {}", resp.statusCode());
                return List.of();
            }

            JsonNode features = objectMapper.readTree(resp.body()).path("features");
            List<AutocompleteSuggestionDto> list = new ArrayList<>();
            Set<String> dedup = new HashSet<>();

            for (JsonNode feature : features) {
                JsonNode props = feature.path("properties");
                if (!"IN".equalsIgnoreCase(props.path("countrycode").asText(""))) {
                    continue;
                }
                JsonNode coords = feature.path("geometry").path("coordinates");
                if (!coords.isArray() || coords.size() < 2) {
                    continue;
                }
                double lon = coords.get(0).asDouble(Double.NaN);
                double lat = coords.get(1).asDouble(Double.NaN);
                if (Double.isNaN(lat) || Double.isNaN(lon)) {
                    continue;
                }

                String osmKey = props.path("osm_key").asText("");
                String osmVal = props.path("osm_value").asText("");
                String type = props.path("type").asText("place");
                // Prefer locality/residential/suburb/district/city/street results over unrelated individual shops unless named match
                String rawName = firstNonBlank(
                        props.path("name").asText(""),
                        props.path("locality").asText(""),
                        props.path("district").asText(""),
                        props.path("city").asText("")
                );
                if (rawName.isBlank()) {
                    continue;
                }
                String city = firstNonBlank(
                        props.path("city").asText(""),
                        props.path("county").asText("").replace(" Tahsil", "").trim(),
                        props.path("state_district").asText("")
                );
                String district = props.path("district").asText("");
                String state = props.path("state").asText("");

                // Avoid confusing "Bhopal, Bhopal" for administrative district nodes when a better district/locality exists
                String displayLocality = rawName;
                if (!district.isBlank() && !district.equalsIgnoreCase(rawName) && !district.equalsIgnoreCase(city)
                        && rawName.matches("(?i)(?:sector|sec|block|phase).*")) {
                    displayLocality = district + " " + rawName;
                }

                String osmType = props.path("osm_type").asText("");
                long osmIdNum = props.path("osm_id").asLong(0L);
                String fullOsmId = (!osmType.isBlank() && osmIdNum > 0)
                        ? osmType.toUpperCase(Locale.ROOT) + osmIdNum
                        : null;

                List<String> labelParts = new ArrayList<>();
                labelParts.add(displayLocality);
                if (!district.isBlank() && !displayLocality.toLowerCase(Locale.ROOT).contains(district.toLowerCase(Locale.ROOT))) {
                    labelParts.add(district);
                }
                if (!city.isBlank() && !city.equalsIgnoreCase(displayLocality)) {
                    labelParts.add(city);
                }
                if (!state.isBlank()) {
                    labelParts.add(state);
                }
                String label = String.join(", ", labelParts);

                String key = displayLocality.toLowerCase(Locale.ROOT) + "|" + city.toLowerCase(Locale.ROOT)
                        + "|" + ("W".equalsIgnoreCase(osmType) || "R".equalsIgnoreCase(osmType) ? "poly" : "pt");
                if (!dedup.add(key)) {
                    continue;
                }

                String parent = dictionary.extractParentArea(displayLocality);
                if (parent == null && !district.isBlank() && !district.equalsIgnoreCase(city)
                        && !district.equalsIgnoreCase(displayLocality)) {
                    parent = district;
                }

                list.add(new AutocompleteSuggestionDto(
                        label, displayLocality, parent, city, state, lat, lon,
                        osmKey + ":" + osmVal + " (" + type + ")", fullOsmId, "Photon-OSM"
                ));
                if (list.size() >= 7) {
                    break;
                }
            }
            return list;
        } catch (Exception e) {
            log.warn("Photon autocomplete failed: {}", e.getMessage());
            return List.of();
        }
    }

    private List<AutocompleteSuggestionDto> fetchNominatimAutocomplete(String query) {
        try {
            String searchQuery = query.toLowerCase(Locale.ROOT).contains("india") ? query : query + ", India";
            String url = "https://nominatim.openstreetmap.org/search?format=jsonv2"
                    + "&addressdetails=1&countrycodes=in&limit=7"
                    + "&viewbox=77.30,23.36,77.55,23.15"
                    + "&q=" + encode(searchQuery);

            JsonNode root = sendNominatimRequest(url);
            if (root == null || !root.isArray()) {
                return List.of();
            }
            List<AutocompleteSuggestionDto> list = new ArrayList<>();
            for (JsonNode item : root) {
                double lat = item.path("lat").asDouble(Double.NaN);
                double lon = item.path("lon").asDouble(Double.NaN);
                if (Double.isNaN(lat) || Double.isNaN(lon)) {
                    continue;
                }
                JsonNode addr = item.path("address");
                String name = extractLocalityName(item, addr, query);
                String city = extractCity(addr);
                String state = addr.path("state").asText("");
                String label = item.path("display_name").asText(name + ", " + city);
                String parent = dictionary.extractParentArea(name);
                String osmTypePrefix = switch (item.path("osm_type").asText("").toLowerCase(Locale.ROOT)) {
                    case "way" -> "W";
                    case "relation" -> "R";
                    case "node" -> "N";
                    default -> "";
                };
                long osmIdVal = item.path("osm_id").asLong(0L);
                String fullOsmId = (!osmTypePrefix.isBlank() && osmIdVal > 0) ? osmTypePrefix + osmIdVal : null;
                list.add(new AutocompleteSuggestionDto(
                        label, name, parent, city, state, lat, lon,
                        item.path("type").asText("place"), fullOsmId, "Nominatim"
                ));
            }
            return list;
        } catch (Exception e) {
            log.warn("Nominatim autocomplete failed: {}", e.getMessage());
            return List.of();
        }
    }

    public GeocodedLocality geocodeAndFetchBoundary(String query, Double selectedLat, Double selectedLng) {
        return geocodeAndFetchBoundary(query, selectedLat, selectedLng, null);
    }

    /**
     * Geocodes a searched locality and fetches its exact GeoJSON polygon via Nominatim
     * (/lookup by OSM ID or /search with polygon_geojson=1).
     * Never silently falls back to city center when an invalid or unresolvable location is searched.
     */
    public GeocodedLocality geocodeAndFetchBoundary(String query, Double selectedLat, Double selectedLng, String selectedOsmId) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("Please enter a locality or sector name and select from autocomplete suggestions.");
        }

        String cleanedQuery = query.trim();
        try {
            JsonNode bestMatch = null;

            // 1. If user picked a suggestion with an OSM ID (e.g. W488508964 / W512982900), lookup exact geometry directly
            if (selectedOsmId != null && !selectedOsmId.isBlank()) {
                String lookupUrl = "https://nominatim.openstreetmap.org/lookup?osm_ids="
                        + encode(selectedOsmId.trim().toUpperCase(Locale.ROOT))
                        + "&format=jsonv2&polygon_geojson=1&addressdetails=1";
                JsonNode lookupRes = sendNominatimRequest(lookupUrl);
                if (lookupRes != null && lookupRes.isArray() && !lookupRes.isEmpty()) {
                    JsonNode candidate = lookupRes.get(0);
                    String geoType = candidate.path("geojson").path("type").asText("");
                    if ("Polygon".equalsIgnoreCase(geoType) || "MultiPolygon".equalsIgnoreCase(geoType)) {
                        bestMatch = candidate;
                    } else if (selectedLat == null || selectedLng == null) {
                        bestMatch = candidate;
                    }
                }
            }

            // 2. Otherwise search Nominatim with polygon_geojson=1
            if (bestMatch == null) {
                String searchParam = cleanedQuery.toLowerCase(Locale.ROOT).contains("india")
                        ? cleanedQuery
                        : cleanedQuery + ", India";

                String url = "https://nominatim.openstreetmap.org/search?format=jsonv2"
                        + "&polygon_geojson=1&addressdetails=1&countrycodes=in&limit=5"
                        + "&viewbox=77.30,23.36,77.55,23.15"
                        + "&q=" + encode(searchParam);

                JsonNode results = sendNominatimRequest(url);
                bestMatch = selectBestMatch(results, cleanedQuery, selectedLat, selectedLng);
            }

            // 3. If Nominatim text search returned empty for a sub-sector (e.g. "Indrapuri C Sector, Bhopal"),
            // try Photon to locate the exact OSM way/node and fetch its polygon via Nominatim /lookup
            if (bestMatch == null && selectedLat == null && selectedLng == null) {
                bestMatch = resolveViaPhotonThenNominatimLookup(cleanedQuery);
            }

            // 4. If user picked coordinates from autocomplete and Nominatim search/lookup didn't return a polygon,
            // do a reverse lookup at those exact coordinates.
            if (bestMatch == null && selectedLat != null && selectedLng != null) {
                String reverseUrl = "https://nominatim.openstreetmap.org/reverse?format=jsonv2"
                        + "&polygon_geojson=1&addressdetails=1&zoom=15"
                        + "&lat=" + selectedLat + "&lon=" + selectedLng;
                JsonNode rev = sendNominatimRequest(reverseUrl);
                if (rev != null && !rev.has("error") && rev.has("lat")) {
                    bestMatch = rev;
                }
            }

            if (bestMatch == null) {
                if (selectedLat != null && selectedLng != null) {
                    String[] parts = cleanedQuery.split(",");
                    String fallbackName = parts[0].trim();
                    String fallbackCity = parts.length > 1 ? parts[1].trim() : "Bhopal";
                    String parentArea = dictionary.extractParentArea(fallbackName);
                    return new GeocodedLocality(
                            fallbackName,
                            parentArea,
                            fallbackCity,
                            "Madhya Pradesh",
                            selectedLat,
                            selectedLng,
                            null,
                            false
                    );
                }
                throw new IllegalArgumentException(
                        "Could not geocode \"" + cleanedQuery + "\" accurately. Please pick a valid locality from the live autocomplete suggestions."
                );
            }

            double lat = bestMatch.has("lat") ? bestMatch.path("lat").asDouble() : selectedLat;
            double lng = bestMatch.has("lon") ? bestMatch.path("lon").asDouble() : selectedLng;

            JsonNode addr = bestMatch.path("address");
            String resolvedType = bestMatch.path("type").asText("");
            String resolvedAddressType = bestMatch.path("addresstype").asText("");
            String resolvedCity = extractCity(addr);
            String resolvedName = extractLocalityName(bestMatch, addr, cleanedQuery);

            if (isGenericCityCentroidFallback(cleanedQuery, resolvedName, resolvedCity, resolvedType, lat, lng)
                    && (selectedLat == null || selectedLng == null)) {
                throw new IllegalArgumentException(
                        "Exact locality \"" + cleanedQuery + "\" was not found in OpenStreetMap. Please choose a specific sector or colony from autocomplete."
                );
            }

            JsonNode geojsonNode = bestMatch.path("geojson");
            String geoType = geojsonNode.path("type").asText("");
            boolean isLocalityPolygon = ("Polygon".equalsIgnoreCase(geoType) || "MultiPolygon".equalsIgnoreCase(geoType))
                    && !List.of("city", "town", "county", "state", "country", "road", "highway").contains(resolvedAddressType.toLowerCase(Locale.ROOT));
            boolean hasExactPolygon = isLocalityPolygon;
            String boundaryGeojson = hasExactPolygon && !geojsonNode.isMissingNode() && !geojsonNode.isNull()
                    ? objectMapper.writeValueAsString(geojsonNode)
                    : null;

            String parentArea = dictionary.extractParentArea(resolvedName);
            if (parentArea == null) {
                String suburb = addr.path("suburb").asText("");
                if (!suburb.isBlank() && !suburb.equalsIgnoreCase(resolvedName) && !suburb.equalsIgnoreCase(resolvedCity)) {
                    parentArea = suburb;
                }
            }
            String state = addr.path("state").asText("Madhya Pradesh");

            return new GeocodedLocality(
                    resolvedName,
                    parentArea,
                    resolvedCity.isBlank() ? "Bhopal" : resolvedCity,
                    state,
                    lat,
                    lng,
                    boundaryGeojson,
                    hasExactPolygon
            );
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            log.error("Geocoding failed for '{}': {}", cleanedQuery, e.getMessage());
            throw new IllegalStateException("Geocoding service temporarily unavailable. Please try again.");
        }
    }

    private JsonNode resolveViaPhotonThenNominatimLookup(String query) {
        List<AutocompleteSuggestionDto> suggestions = fetchPhotonAutocomplete(query);
        if (suggestions.isEmpty()) {
            return null;
        }
        String primaryToken = query.split(",")[0].trim().toLowerCase(Locale.ROOT);
        for (AutocompleteSuggestionDto s : suggestions) {
            String candidate = (s.name() + " " + s.label()).toLowerCase(Locale.ROOT);
            boolean tokenMatches = Arrays.stream(primaryToken.split("\\s+"))
                    .filter(t -> t.length() >= 3)
                    .anyMatch(candidate::contains);
            if (!tokenMatches) {
                continue;
            }
            if (s.osmId() != null && !s.osmId().isBlank()) {
                String lookupUrl = "https://nominatim.openstreetmap.org/lookup?osm_ids="
                        + encode(s.osmId()) + "&format=jsonv2&polygon_geojson=1&addressdetails=1";
                JsonNode res = sendNominatimRequest(lookupUrl);
                if (res != null && res.isArray() && !res.isEmpty()) {
                    return res.get(0);
                }
            }
        }
        return null;
    }

    /**
     * Queries OpenStreetMap Overpass API mirrors for live nearest Police Stations (Thanas) and Hospitals,
     * with Geoapify Places fallback when Overpass returns 5xx/rate limits.
     */
    public List<SafeHavenDto> fetchNearbySafeHavens(double lat, double lng) {
        String overpassQuery = String.format(Locale.ROOT,
                "[out:json][timeout:8];("
                        + "node[\"amenity\"=\"police\"](around:3500,%.6f,%.6f);"
                        + "way[\"amenity\"=\"police\"](around:3500,%.6f,%.6f);"
                        + "node[\"amenity\"=\"hospital\"](around:3500,%.6f,%.6f);"
                        + "way[\"amenity\"=\"hospital\"](around:3500,%.6f,%.6f);"
                        + ");out center 30;",
                lat, lng, lat, lng, lat, lng, lat, lng
        );

        for (String endpoint : List.of(
                "https://overpass-api.de/api/interpreter",
                "https://overpass.kumi.systems/api/interpreter")) {
            List<SafeHavenDto> overpassResults = queryOverpassEndpoint(endpoint, overpassQuery, lat, lng);
            if (!overpassResults.isEmpty()) {
                return overpassResults;
            }
        }

        if (geoapifyApiKey != null && !geoapifyApiKey.isBlank()) {
            return queryGeoapifySafeHavens(lat, lng);
        }
        return List.of();
    }

    private List<SafeHavenDto> queryOverpassEndpoint(String endpoint, String overpassQuery, double lat, double lng) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                    .header("User-Agent", nominatimUserAgent)
                    .POST(HttpRequest.BodyPublishers.ofString("data=" + encode(overpassQuery)))
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                log.warn("Overpass API {} returned status {}", endpoint, resp.statusCode());
                return List.of();
            }

            JsonNode elements = objectMapper.readTree(resp.body()).path("elements");
            List<SafeHavenDto> results = new ArrayList<>();
            Set<String> seen = new HashSet<>();

            for (JsonNode el : elements) {
                JsonNode tags = el.path("tags");
                String amenity = tags.path("amenity").asText("");
                if (amenity.isBlank()) {
                    continue;
                }
                double elLat = el.has("lat") ? el.path("lat").asDouble() : el.path("center").path("lat").asDouble(Double.NaN);
                double elLng = el.has("lon") ? el.path("lon").asDouble() : el.path("center").path("lon").asDouble(Double.NaN);
                if (Double.isNaN(elLat) || Double.isNaN(elLng)) {
                    continue;
                }

                String type = "police".equals(amenity) ? "POLICE_STATION" : "HOSPITAL";
                String name = firstNonBlank(
                        tags.path("name").asText(""),
                        tags.path("name:en").asText(""),
                        "police".equals(amenity) ? "Police Station (OSM)" : "Hospital (OSM)"
                );
                String dedup = type + "|" + name.toLowerCase(Locale.ROOT);
                if (!seen.add(dedup)) {
                    continue;
                }

                String address = firstNonBlank(
                        tags.path("addr:full").asText(""),
                        tags.path("addr:street").asText(""),
                        tags.path("addr:suburb").asText("")
                );
                String phone = firstNonBlank(tags.path("phone").asText(""), tags.path("contact:phone").asText(""));
                double dist = round2(haversineKm(lat, lng, elLat, elLng));
                results.add(new SafeHavenDto(name, type, elLat, elLng, dist, address, phone));
            }

            results.sort(Comparator.comparingDouble(SafeHavenDto::distanceKm));
            return results.size() > 14 ? results.subList(0, 14) : results;
        } catch (Exception e) {
            log.warn("Overpass safe-havens lookup failed on {}: {}", endpoint, e.getMessage());
            return List.of();
        }
    }

    private List<SafeHavenDto> queryGeoapifySafeHavens(double lat, double lng) {
        List<SafeHavenDto> results = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String cat : List.of("service.police", "healthcare.hospital")) {
            try {
                String url = String.format(Locale.ROOT,
                        "https://api.geoapify.com/v2/places?categories=%s&filter=circle:%.6f,%.6f,3500&limit=8&apiKey=%s",
                        encode(cat), lng, lat, encode(geoapifyApiKey));
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                        .timeout(REQUEST_TIMEOUT)
                        .GET()
                        .build();
                HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() != 200) {
                    continue;
                }
                JsonNode features = objectMapper.readTree(resp.body()).path("features");
                for (JsonNode f : features) {
                    JsonNode p = f.path("properties");
                    double elLat = p.path("lat").asDouble(Double.NaN);
                    double elLng = p.path("lon").asDouble(Double.NaN);
                    if (Double.isNaN(elLat) || Double.isNaN(elLng)) {
                        continue;
                    }
                    String type = cat.contains("police") ? "POLICE_STATION" : "HOSPITAL";
                    String name = firstNonBlank(
                            p.path("name").asText(""),
                            p.path("address_line1").asText(""),
                            type.equals("POLICE_STATION") ? "Police Station" : "Hospital"
                    );
                    if (!seen.add(type + "|" + name.toLowerCase(Locale.ROOT))) {
                        continue;
                    }
                    String address = firstNonBlank(
                            p.path("datasource").path("raw").path("full").asText(""),
                            p.path("address_line2").asText(""),
                            p.path("formatted").asText("")
                    );
                    double dist = round2(haversineKm(lat, lng, elLat, elLng));
                    results.add(new SafeHavenDto(name, type, elLat, elLng, dist, address, ""));
                }
            } catch (Exception e) {
                log.warn("Geoapify Places lookup failed for {}: {}", cat, e.getMessage());
            }
        }
        results.sort(Comparator.comparingDouble(SafeHavenDto::distanceKm));
        return results.size() > 14 ? results.subList(0, 14) : results;
    }

    public static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        final double R = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return R * c;
    }

    private JsonNode sendNominatimRequest(String url) {
        JsonNode cached = nominatimCache.get(url);
        if (cached != null) {
            return cached;
        }
        synchronized (nominatimRateLock) {
            JsonNode again = nominatimCache.get(url);
            if (again != null) {
                return again;
            }
            long now = System.currentTimeMillis();
            long waitMs = NOMINATIM_MIN_INTERVAL_MS - (now - lastNominatimCallMs);
            if (waitMs > 0) {
                try {
                    Thread.sleep(waitMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
            lastNominatimCallMs = System.currentTimeMillis();

            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                        .timeout(REQUEST_TIMEOUT)
                        .header("User-Agent", nominatimUserAgent)
                        .header("Accept", "application/json")
                        .GET()
                        .build();
                HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() != 200) {
                    log.warn("Nominatim HTTP {} for {}: {}", resp.statusCode(), url, resp.body());
                    return null;
                }
                JsonNode parsed = objectMapper.readTree(resp.body());
                nominatimCache.put(url, parsed);
                return parsed;
            } catch (Exception e) {
                log.warn("Nominatim request error for {}: {}", url, e.getMessage());
                return null;
            }
        }
    }

    private JsonNode selectBestMatch(JsonNode results, String query, Double selectedLat, Double selectedLng) {
        if (results == null || !results.isArray() || results.isEmpty()) {
            return null;
        }
        JsonNode best = null;
        double bestScore = -1.0;

        for (JsonNode item : results) {
            double score = 0.0;
            String geoType = item.path("geojson").path("type").asText("");
            if ("Polygon".equalsIgnoreCase(geoType) || "MultiPolygon".equalsIgnoreCase(geoType)) {
                score += 6.0;
            }
            String placeType = item.path("type").asText("");
            if (List.of("suburb", "neighbourhood", "quarter", "residential", "city_district").contains(placeType)) {
                score += 3.0;
            }
            if (selectedLat != null && selectedLng != null) {
                double dist = haversineKm(selectedLat, selectedLng, item.path("lat").asDouble(), item.path("lon").asDouble());
                if (dist <= 3.0) {
                    score += 6.0 - dist;
                }
            }
            String display = item.path("display_name").asText("").toLowerCase(Locale.ROOT);
            String firstToken = query.split(",")[0].trim().toLowerCase(Locale.ROOT);
            if (!firstToken.isBlank() && display.contains(firstToken)) {
                score += 2.0;
            }
            if (score > bestScore) {
                bestScore = score;
                best = item;
            }
        }
        return best;
    }

    private boolean isGenericCityCentroidFallback(
            String query, String resolvedName, String resolvedCity, String resolvedType, double lat, double lng) {
        String primaryToken = query.split(",")[0].trim().toLowerCase(Locale.ROOT);
        boolean userAskedForCityOnly = !resolvedCity.isBlank() && primaryToken.equalsIgnoreCase(resolvedCity);
        if (userAskedForCityOnly) {
            return false;
        }
        boolean resolvedIsCityOrAdmin = List.of("city", "town", "administrative", "state").contains(resolvedType.toLowerCase(Locale.ROOT));
        boolean veryCloseToBhopalCenter = haversineKm(lat, lng, BHOPAL_LAT, BHOPAL_LNG) < 0.35
                && !primaryToken.contains("bhopal")
                && !primaryToken.contains("old bhopal")
                && !primaryToken.contains("peer gate");
        return (resolvedIsCityOrAdmin && resolvedName.equalsIgnoreCase(resolvedCity)) || veryCloseToBhopalCenter;
    }

    private String extractLocalityName(JsonNode item, JsonNode addr, String fallbackQuery) {
        String candidate = firstNonBlank(
                addr.path("neighbourhood").asText(""),
                addr.path("residential").asText(""),
                addr.path("quarter").asText(""),
                addr.path("suburb").asText(""),
                item.path("name").asText(""),
                addr.path("city_district").asText("")
        );
        if (!candidate.isBlank()) {
            return candidate;
        }
        return fallbackQuery.split(",")[0].trim();
    }

    private String extractCity(JsonNode addr) {
        return firstNonBlank(
                addr.path("city").asText(""),
                addr.path("town").asText(""),
                addr.path("state_district").asText("").replace(" District", "").trim(),
                addr.path("county").asText("").replace(" Tahsil", "").trim()
        );
    }

    private String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    private double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
