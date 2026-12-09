package com.safelocality.controller;

import com.safelocality.dto.*;
import com.safelocality.service.AreaIntelligenceService;
import com.safelocality.service.GeospatialService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
@CrossOrigin(origins = "*")
public class AreaController {

    private final AreaIntelligenceService areaIntelligenceService;
    private final GeospatialService geospatialService;

    @Value("${safelocality.geoapify.api-key:}")
    private String geoapifyApiKey;

    public AreaController(
            AreaIntelligenceService areaIntelligenceService,
            GeospatialService geospatialService
    ) {
        this.areaIntelligenceService = areaIntelligenceService;
        this.geospatialService = geospatialService;
    }

    @GetMapping("/config/public")
    public Map<String, Object> publicConfig() {
        return Map.of(
                "geoapifyEnabled", geoapifyApiKey != null && !geoapifyApiKey.isBlank(),
                "geoapifyApiKey", geoapifyApiKey == null ? "" : geoapifyApiKey,
                "defaultCenterLat", 23.2599,
                "defaultCenterLng", 77.4126,
                "defaultZoom", 12
        );
    }

    @GetMapping("/areas/autocomplete")
    public List<AutocompleteSuggestionDto> autocomplete(@RequestParam("q") String query) {
        return geospatialService.autocomplete(query);
    }

    @GetMapping("/areas/search")
    public AreaSearchResponse searchArea(
            @RequestParam("q") String query,
            @RequestParam(value = "lat", required = false) Double lat,
            @RequestParam(value = "lng", required = false) Double lng,
            @RequestParam(value = "osmId", required = false) String osmId,
            @RequestParam(value = "refresh", defaultValue = "false") boolean refresh
    ) {
        return areaIntelligenceService.searchArea(query, lat, lng, osmId, refresh);
    }

    @PostMapping("/admin/backfill")
    public BackfillResponse backfill(
            @RequestParam("area") String area,
            @RequestParam(value = "months", defaultValue = "24") int months
    ) {
        return areaIntelligenceService.backfillArea(area, months);
    }

    @GetMapping("/areas/compare")
    public CompareAreasResponse compareAreas(
            @RequestParam("a") String areaA,
            @RequestParam("b") String areaB
    ) {
        return areaIntelligenceService.compareAreas(areaA, areaB);
    }

    @PostMapping("/reviews")
    public ResponseEntity<ReviewDto> createReview(@RequestBody ReviewRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(areaIntelligenceService.addReview(request));
    }

    @PostMapping("/reviews/{id}/vote")
    public ReviewDto voteReview(
            @PathVariable("id") Long id,
            @RequestBody(required = false) VoteRequest request
    ) {
        String voteType = request != null && request.voteType() != null ? request.voteType() : "HELPFUL";
        return areaIntelligenceService.voteReview(id, voteType);
    }

    @PostMapping("/incidents/{id}/dispute")
    public IncidentDto disputeIncident(
            @PathVariable("id") Long id,
            @RequestBody DisputeRequest request
    ) {
        return areaIntelligenceService.disputeIncident(id, request);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleBadRequest(IllegalArgumentException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> handleServiceError(IllegalStateException ex) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", ex.getMessage()));
    }
}
