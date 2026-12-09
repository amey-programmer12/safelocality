package com.safelocality.service;

import com.safelocality.dto.*;
import com.safelocality.entity.*;
import com.safelocality.repository.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Primary orchestration service for SafeLocality:
 * - Geocoding & exact boundary lookup (with zero silent city-center fallback)
 * - MySQL-first caching via last_fetched_at (0 external AI/news quota on repeat searches)
 * - Police Jurisdiction (Thana) persistence & Overpass Safe Havens
 * - Two-Tier result separation (Tier 1 Exact Area vs Tier 2 Parent/Surrounding 1.5 km via Haversine)
 * - Multi-source live + historical backfill + daily @Scheduled archiver
 * - Public Reviews (strictly separate track) & Local News Disputes
 */
@Service
public class AreaIntelligenceService {

    private static final Logger log = LoggerFactory.getLogger(AreaIntelligenceService.class);

    private final LocalityRepository localityRepository;
    private final IncidentRepository incidentRepository;
    private final NewsDisputeRepository newsDisputeRepository;
    private final PublicReviewRepository publicReviewRepository;
    private final GeospatialService geospatialService;
    private final MultiSourceNewsService multiSourceNewsService;
    private final NewsVerificationService verificationService;

    @Value("${safelocality.nearby.radius-km:1.5}")
    private double nearbyRadiusKm;

    @Value("${safelocality.cache.ttl-hours:6}")
    private long cacheTtlHours;

    public AreaIntelligenceService(
            LocalityRepository localityRepository,
            IncidentRepository incidentRepository,
            NewsDisputeRepository newsDisputeRepository,
            PublicReviewRepository publicReviewRepository,
            GeospatialService geospatialService,
            MultiSourceNewsService multiSourceNewsService,
            NewsVerificationService verificationService
    ) {
        this.localityRepository = localityRepository;
        this.incidentRepository = incidentRepository;
        this.newsDisputeRepository = newsDisputeRepository;
        this.publicReviewRepository = publicReviewRepository;
        this.geospatialService = geospatialService;
        this.multiSourceNewsService = multiSourceNewsService;
        this.verificationService = verificationService;
    }

    @Transactional
    public AreaSearchResponse searchArea(String query, Double lat, Double lng) {
        return searchArea(query, lat, lng, null, false);
    }

    @Transactional
    public AreaSearchResponse searchArea(String query, Double lat, Double lng, String osmId) {
        return searchArea(query, lat, lng, osmId, false);
    }

    /**
     * Searches a locality with MySQL-first caching, exact boundary persistence, nearest police
     * jurisdiction resolution, and Tier 1 vs Tier 2 separation.
     */
    @Transactional
    public AreaSearchResponse searchArea(String query, Double lat, Double lng, String osmId, boolean forceRefresh) {
        GeospatialService.GeocodedLocality geo = geospatialService.geocodeAndFetchBoundary(query, lat, lng, osmId);
        Locality locality = upsertLocality(geo);

        List<SafeHavenDto> safeHavens = geospatialService.fetchNearbySafeHavens(
                locality.getLatitude().doubleValue(),
                locality.getLongitude().doubleValue()
        );
        updateNearestPoliceStation(locality, safeHavens);

        Locality parentLocality = ensureParentLocalityIfApplicable(locality);

        boolean cacheValid = !forceRefresh
                && locality.getLastFetchedAt() != null
                && locality.getLastFetchedAt().isAfter(Instant.now().minus(Duration.ofHours(Math.max(1, cacheTtlHours))));

        String healthNote;
        boolean cacheHit;
        if (cacheValid) {
            cacheHit = true;
            healthNote = "Served from MySQL cache (0 external news/AI quota used; click Refresh Live News to re-query).";
        } else {
            cacheHit = false;
            MultiSourceNewsService.ArchiveStats stats = multiSourceNewsService.collectAndArchiveForLocality(locality);
            locality.setLastFetchedAt(Instant.now());
            localityRepository.save(locality);

            if (parentLocality != null) {
                boolean parentFresh = parentLocality.getLastFetchedAt() != null
                        && parentLocality.getLastFetchedAt().isAfter(Instant.now().minus(Duration.ofHours(Math.max(1, cacheTtlHours))));
                if (forceRefresh || !parentFresh) {
                    multiSourceNewsService.collectAndArchiveForLocality(parentLocality);
                    parentLocality.setLastFetchedAt(Instant.now());
                    localityRepository.save(parentLocality);
                }
            }
            healthNote = stats.healthNote();
        }

        return buildAreaResponse(locality, geo.hasExactPolygon(), healthNote, safeHavens, cacheHit);
    }

    @Transactional(readOnly = true)
    public AreaSearchResponse buildAreaResponse(Locality locality, boolean hasExactPolygon, String sourceHealthNote) {
        List<SafeHavenDto> safeHavens = geospatialService.fetchNearbySafeHavens(
                locality.getLatitude().doubleValue(),
                locality.getLongitude().doubleValue()
        );
        return buildAreaResponse(locality, hasExactPolygon, sourceHealthNote, safeHavens, false);
    }

    /**
     * Builds the complete AreaSearchResponse from persisted DB data + Safe Havens.
     */
    @Transactional(readOnly = true)
    public AreaSearchResponse buildAreaResponse(
            Locality locality,
            boolean hasExactPolygon,
            String sourceHealthNote,
            List<SafeHavenDto> safeHavens,
            boolean cacheHit
    ) {
        double centerLat = locality.getLatitude().doubleValue();
        double centerLng = locality.getLongitude().doubleValue();

        // Tier 1: Exact locality incidents & reviews
        List<Incident> tier1Entities = incidentRepository.findByLocalityIdOrderByIncidentDateDescIdDesc(locality.getId());
        List<PublicReview> tier1ReviewEntities = publicReviewRepository.findByLocalityIdOrderByCreatedAtDesc(locality.getId());

        // Tier 2: Parent colony + any other locality in same city within Haversine radius (default 1.5 km)
        List<Locality> nearbyLocalities = findTier2Localities(locality);
        List<Long> tier2Ids = nearbyLocalities.stream().map(Locality::getId).toList();

        List<Incident> tier2Entities = tier2Ids.isEmpty()
                ? List.of()
                : incidentRepository.findByLocalityIdInOrderByIncidentDateDescIdDesc(tier2Ids);
        List<PublicReview> tier2ReviewEntities = tier2Ids.isEmpty()
                ? List.of()
                : publicReviewRepository.findByLocalityIdInOrderByCreatedAtDesc(tier2Ids);

        List<IncidentDto> tier1Dtos = tier1Entities.stream()
                .map(i -> toIncidentDto(i, 0.0))
                .toList();

        List<IncidentDto> tier2Dtos = tier2Entities.stream()
                .map(i -> {
                    double dist = GeospatialService.haversineKm(
                            centerLat, centerLng,
                            i.getLocality().getLatitude().doubleValue(),
                            i.getLocality().getLongitude().doubleValue()
                    );
                    return toIncidentDto(i, Math.round(dist * 100.0) / 100.0);
                })
                .toList();

        List<ReviewDto> tier1Reviews = tier1ReviewEntities.stream().map(this::toReviewDto).toList();
        List<ReviewDto> tier2Reviews = tier2ReviewEntities.stream().map(this::toReviewDto).toList();

        String resolvedPoliceStation = locality.getPoliceStation();
        if (resolvedPoliceStation == null || resolvedPoliceStation.isBlank()) {
            resolvedPoliceStation = safeHavens.stream()
                    .filter(s -> "POLICE_STATION".equals(s.type()))
                    .map(s -> s.name() + " (" + s.distanceKm() + " km)")
                    .findFirst()
                    .orElse(null);
        }

        // Category counts (Tier 1 active, excluding DISPUTED_BY_LOCALS)
        Map<String, Long> categoryCounts = new LinkedHashMap<>();
        for (String cat : List.of("THEFT", "SNATCHING", "ROBBERY", "ASSAULT", "MURDER")) {
            categoryCounts.put(cat, 0L);
        }
        long activeTier1Count = 0;
        for (Incident inc : tier1Entities) {
            if (!"DISPUTED_BY_LOCALS".equalsIgnoreCase(inc.getVerificationStatus())) {
                categoryCounts.merge(inc.getCrimeType(), 1L, Long::sum);
                activeTier1Count++;
            }
        }

        String emptyStateMessage = activeTier1Count == 0
                ? "0 verified crime reports found for this area"
                : null;
        String riskLevel = determineHonestRiskLevel(tier1Entities, activeTier1Count);

        NewsVerificationService.ReliabilityAssessment reliability = verificationService.computeReliabilityScore(
                hasExactPolygon,
                safeHavens.size(),
                tier1Entities,
                tier2Entities,
                tier1Reviews.size()
        );

        return new AreaSearchResponse(
                locality.getId(),
                locality.getName(),
                locality.getParentArea(),
                locality.getCity(),
                locality.getState(),
                centerLat,
                centerLng,
                locality.getBoundaryGeojson(),
                hasExactPolygon,
                hasExactPolygon ? 0 : 350,
                resolvedPoliceStation,
                locality.getLastFetchedAt(),
                cacheHit,
                reliability.score(),
                reliability.breakdown(),
                riskLevel,
                emptyStateMessage,
                categoryCounts,
                tier1Dtos,
                tier2Dtos,
                tier1Reviews,
                tier2Reviews,
                safeHavens,
                sourceHealthNote
        );
    }

    /**
     * Historical month-by-month backfill using chunked date queries (after:YYYY-MM-DD before:YYYY-MM-DD).
     */
    @Transactional
    public BackfillResponse backfillArea(String areaQuery, int months) {
        int clampedMonths = Math.max(1, Math.min(36, months));
        GeospatialService.GeocodedLocality geo = geospatialService.geocodeAndFetchBoundary(areaQuery, null, null);
        Locality locality = upsertLocality(geo);

        int totalFetched = 0;
        int totalPassed = 0;
        int totalIncidents = 0;
        int totalSources = 0;

        LocalDate today = LocalDate.now();
        for (int m = 0; m < clampedMonths; m++) {
            LocalDate windowEnd = today.minusMonths(m).plusDays(1);
            LocalDate windowStart = today.minusMonths(m + 1L);
            MultiSourceNewsService.ArchiveStats stats = multiSourceNewsService.collectAndArchiveWindow(
                    locality, windowStart, windowEnd);
            totalFetched += stats.articlesFetched();
            totalPassed += stats.articlesPassedVerification();
            totalIncidents += stats.incidentsCreatedOrUpdated();
            totalSources += stats.sourcesArchived();
        }
        locality.setLastFetchedAt(Instant.now());
        localityRepository.save(locality);

        return new BackfillResponse(
                locality.getName(),
                locality.getCity(),
                clampedMonths,
                totalFetched,
                totalPassed,
                totalIncidents,
                totalSources,
                "Historical chunked backfill completed across " + clampedMonths + " monthly windows."
        );
    }

    /**
     * Automated daily background news archiver across all tracked localities in MySQL.
     */
    @Scheduled(cron = "${safelocality.scheduler.daily-cron:0 30 2 * * *}")
    public void runDailyNewsArchiver() {
        List<Locality> tracked = localityRepository.findAll();
        if (tracked.isEmpty()) {
            return;
        }
        log.info("Starting daily scheduled SafeLocality news archiver for {} localities", tracked.size());
        for (Locality loc : tracked) {
            try {
                multiSourceNewsService.collectAndArchiveForLocality(loc);
                loc.setLastFetchedAt(Instant.now());
                localityRepository.save(loc);
            } catch (Exception e) {
                log.warn("Scheduled archive failed for {} ({}): {}", loc.getName(), loc.getCity(), e.getMessage());
            }
        }
    }

    /**
     * Side-by-side live comparison of any two searched localities.
     */
    @Transactional
    public CompareAreasResponse compareAreas(String queryA, String queryB) {
        AreaSearchResponse areaA = searchArea(queryA, null, null, null, false);
        AreaSearchResponse areaB = searchArea(queryB, null, null, null, false);

        long activeA = areaA.tier1Incidents().stream().filter(i -> !i.disputed()).count();
        long activeB = areaB.tier1Incidents().stream().filter(i -> !i.disputed()).count();

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("areaAName", areaA.name());
        summary.put("areaBName", areaB.name());
        summary.put("areaATier1ActiveCount", activeA);
        summary.put("areaBTier1ActiveCount", activeB);
        summary.put("areaATier2Count", areaA.tier2NearbyIncidents().size());
        summary.put("areaBTier2Count", areaB.tier2NearbyIncidents().size());
        summary.put("areaAReliabilityScore", areaA.reliabilityScore());
        summary.put("areaBReliabilityScore", areaB.reliabilityScore());
        summary.put("areaAReviewsCount", areaA.tier1Reviews().size());
        summary.put("areaBReviewsCount", areaB.tier1Reviews().size());
        summary.put("higherReliabilityArea",
                areaA.reliabilityScore() == areaB.reliabilityScore()
                        ? "Equal"
                        : (areaA.reliabilityScore() > areaB.reliabilityScore() ? areaA.name() : areaB.name()));

        return new CompareAreasResponse(areaA, areaB, summary);
    }

    @Transactional
    public ReviewDto addReview(ReviewRequest req) {
        if (req.localityId() == null) {
            throw new IllegalArgumentException("Locality must be searched and selected before posting a review.");
        }
        if (req.commentText() == null || req.commentText().trim().length() < 8) {
            throw new IllegalArgumentException("Please enter at least 8 characters describing your street-level observation.");
        }
        Locality locality = localityRepository.findById(req.localityId())
                .orElseThrow(() -> new IllegalArgumentException("Locality not found."));

        PublicReview review = new PublicReview();
        review.setLocality(locality);
        review.setIssueType(req.issueType() == null || req.issueType().isBlank() ? "GENERAL_SAFETY" : req.issueType().trim());
        review.setTimeWindow(req.timeWindow() == null || req.timeWindow().isBlank() ? "NIGHT" : req.timeWindow().trim());
        review.setCommentText(req.commentText().trim());
        review.setHelpfulVotes(0);
        review.setImprovedFlags(0);

        PublicReview saved = publicReviewRepository.save(review);
        return toReviewDto(saved);
    }

    @Transactional
    public ReviewDto voteReview(Long reviewId, String voteType) {
        PublicReview review = publicReviewRepository.findById(reviewId)
                .orElseThrow(() -> new IllegalArgumentException("Review not found: " + reviewId));

        if ("IMPROVED".equalsIgnoreCase(voteType)) {
            review.setImprovedFlags(review.getImprovedFlags() + 1);
        } else {
            review.setHelpfulVotes(review.getHelpfulVotes() + 1);
        }
        return toReviewDto(publicReviewRepository.save(review));
    }

    @Transactional
    public IncidentDto disputeIncident(Long incidentId, DisputeRequest req) {
        Incident incident = incidentRepository.findById(incidentId)
                .orElseThrow(() -> new IllegalArgumentException("Incident not found: " + incidentId));

        if (req.reason() == null || req.reason().isBlank()) {
            throw new IllegalArgumentException("Dispute reason is required.");
        }

        NewsDispute dispute = new NewsDispute();
        dispute.setIncident(incident);
        dispute.setReason(req.reason().trim());
        dispute.setDetails(req.details() != null ? req.details().trim() : null);
        newsDisputeRepository.saveAndFlush(dispute);

        long disputeCount = newsDisputeRepository.countByIncidentId(incidentId);
        incident.setVerificationStatus(
                verificationService.resolveVerificationStatus(incident.getCorroborationCount(), disputeCount)
        );
        Incident updated = incidentRepository.saveAndFlush(incident);
        return toIncidentDto(updated, 0.0);
    }

    private Locality upsertLocality(GeospatialService.GeocodedLocality geo) {
        Locality locality = localityRepository
                .findByNameIgnoreCaseAndCityIgnoreCase(geo.name(), geo.city())
                .orElseGet(Locality::new);

        locality.setName(geo.name());
        if (locality.getParentArea() == null || locality.getParentArea().isBlank()) {
            locality.setParentArea(geo.parentArea());
        }
        locality.setCity(geo.city());
        locality.setState(geo.state());
        locality.setLatitude(BigDecimal.valueOf(geo.latitude()));
        locality.setLongitude(BigDecimal.valueOf(geo.longitude()));
        if (geo.boundaryGeojson() != null && !geo.boundaryGeojson().isBlank()) {
            locality.setBoundaryGeojson(geo.boundaryGeojson());
        }
        return localityRepository.saveAndFlush(locality);
    }

    private void updateNearestPoliceStation(Locality locality, List<SafeHavenDto> safeHavens) {
        if (safeHavens == null || safeHavens.isEmpty()) {
            return;
        }
        safeHavens.stream()
                .filter(s -> "POLICE_STATION".equals(s.type()))
                .findFirst()
                .ifPresent(ps -> {
                    String formatted = ps.name() + " (" + ps.distanceKm() + " km)";
                    if (formatted.length() > 150) {
                        formatted = formatted.substring(0, 150);
                    }
                    if (!formatted.equals(locality.getPoliceStation())) {
                        locality.setPoliceStation(formatted);
                        localityRepository.save(locality);
                    }
                });
    }

    private Locality ensureParentLocalityIfApplicable(Locality child) {
        if (child.getParentArea() == null || child.getParentArea().isBlank()
                || child.getParentArea().equalsIgnoreCase(child.getName())) {
            return null;
        }
        Optional<Locality> existing = localityRepository.findByNameIgnoreCaseAndCityIgnoreCase(
                child.getParentArea(), child.getCity());
        if (existing.isPresent()) {
            return existing.get();
        }
        try {
            GeospatialService.GeocodedLocality parentGeo = geospatialService.geocodeAndFetchBoundary(
                    child.getParentArea() + ", " + child.getCity(), null, null);
            return upsertLocality(parentGeo);
        } catch (Exception e) {
            log.debug("Could not auto-resolve parent area '{}': {}", child.getParentArea(), e.getMessage());
            return null;
        }
    }

    private List<Locality> findTier2Localities(Locality center) {
        List<Locality> cityLocalities = localityRepository.findByCityIgnoreCase(center.getCity());
        double lat1 = center.getLatitude().doubleValue();
        double lng1 = center.getLongitude().doubleValue();

        return cityLocalities.stream()
                .filter(other -> !other.getId().equals(center.getId()))
                .filter(other -> {
                    boolean matchesParent = center.getParentArea() != null
                            && !center.getParentArea().isBlank()
                            && (center.getParentArea().equalsIgnoreCase(other.getName())
                                || center.getParentArea().equalsIgnoreCase(other.getParentArea()));
                    boolean isChildOfCenter = center.getName().equalsIgnoreCase(other.getParentArea());
                    double distKm = GeospatialService.haversineKm(
                            lat1, lng1, other.getLatitude().doubleValue(), other.getLongitude().doubleValue());
                    return matchesParent || isChildOfCenter || distKm <= nearbyRadiusKm;
                })
                .collect(Collectors.toList());
    }

    private String determineHonestRiskLevel(List<Incident> tier1Entities, long activeCount) {
        if (activeCount == 0) {
            return "NO_VERIFIED_REPORTS";
        }
        long severeCount = tier1Entities.stream()
                .filter(i -> !"DISPUTED_BY_LOCALS".equalsIgnoreCase(i.getVerificationStatus()))
                .filter(i -> List.of("MURDER", "ROBBERY", "ASSAULT").contains(i.getCrimeType()))
                .count();
        if (severeCount >= 3 || activeCount >= 8) {
            return "ELEVATED";
        }
        if (activeCount >= 3 || severeCount >= 1) {
            return "MODERATE";
        }
        return "LOW_REPORTED_VOLUME";
    }

    private IncidentDto toIncidentDto(Incident i, double distanceKm) {
        long disputeCount = newsDisputeRepository.countByIncidentId(i.getId());
        boolean disputed = "DISPUTED_BY_LOCALS".equalsIgnoreCase(i.getVerificationStatus()) || disputeCount > 0;
        List<IncidentSourceDto> sourceDtos = i.getSources().stream()
                .map(s -> new IncidentSourceDto(
                        s.getId(), s.getPublisher(), s.getHeadline(), s.getSourceUrl(), s.getPublishedDate()))
                .toList();

        String exactLoc = (i.getExactLocation() != null && !i.getExactLocation().isBlank())
                ? i.getExactLocation()
                : i.getLocality().getName();
        String policeJurisdiction = (i.getLocality().getPoliceStation() != null && !i.getLocality().getPoliceStation().isBlank())
                ? i.getLocality().getPoliceStation()
                : "Check nearest Thana";
        String summary = (i.getSummary() != null && !i.getSummary().isBlank())
                ? i.getSummary()
                : i.getPrimaryHeadline();

        return new IncidentDto(
                i.getId(),
                i.getLocality().getId(),
                i.getLocality().getName(),
                i.getCrimeType(),
                i.getIncidentDate(),
                exactLoc,
                policeJurisdiction,
                summary,
                i.getSourceType(),
                i.getPrimaryHeadline(),
                i.getCorroborationCount(),
                i.getVerificationStatus(),
                verificationService.formatVerificationLabel(i.getVerificationStatus()),
                disputed,
                disputeCount,
                distanceKm,
                i.getLocality().getLatitude().doubleValue(),
                i.getLocality().getLongitude().doubleValue(),
                sourceDtos
        );
    }

    private ReviewDto toReviewDto(PublicReview r) {
        return new ReviewDto(
                r.getId(),
                r.getLocality().getId(),
                r.getLocality().getName(),
                r.getIssueType(),
                r.getTimeWindow(),
                r.getCommentText(),
                r.getHelpfulVotes(),
                r.getImprovedFlags(),
                r.getCreatedAt()
        );
    }
}
