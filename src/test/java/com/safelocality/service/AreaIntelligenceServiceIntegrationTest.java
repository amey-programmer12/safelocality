package com.safelocality.service;

import com.safelocality.dto.AreaSearchResponse;
import com.safelocality.dto.DisputeRequest;
import com.safelocality.dto.ReviewRequest;
import com.safelocality.entity.Incident;
import com.safelocality.entity.IncidentSource;
import com.safelocality.entity.Locality;
import com.safelocality.repository.IncidentRepository;
import com.safelocality.repository.IncidentSourceRepository;
import com.safelocality.repository.LocalityRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class AreaIntelligenceServiceIntegrationTest {

    @Autowired
    private AreaIntelligenceService areaService;

    @Autowired
    private LocalityRepository localityRepository;

    @Autowired
    private IncidentRepository incidentRepository;

    @Autowired
    private IncidentSourceRepository incidentSourceRepository;

    @MockBean
    private GeospatialService geospatialService;

    @Test
    void separatesTier1AndTier2HonestEmptyStateDisputesAndSeparateReviews() {
        when(geospatialService.fetchNearbySafeHavens(anyDouble(), anyDouble())).thenReturn(List.of());

        Locality parentIndrapuri = new Locality();
        parentIndrapuri.setName("Indrapuri");
        parentIndrapuri.setCity("Bhopal");
        parentIndrapuri.setState("Madhya Pradesh");
        parentIndrapuri.setLatitude(BigDecimal.valueOf(23.2510));
        parentIndrapuri.setLongitude(BigDecimal.valueOf(77.4630));
        parentIndrapuri = localityRepository.saveAndFlush(parentIndrapuri);

        Locality sectorC = new Locality();
        sectorC.setName("Indrapuri C Sector");
        sectorC.setParentArea("Indrapuri");
        sectorC.setCity("Bhopal");
        sectorC.setState("Madhya Pradesh");
        sectorC.setLatitude(BigDecimal.valueOf(23.2535));
        sectorC.setLongitude(BigDecimal.valueOf(77.4650));
        sectorC = localityRepository.saveAndFlush(sectorC);

        // 1. Before any incidents exist in Sector C, Tier 1 must show honest empty state
        AreaSearchResponse initialResp = areaService.buildAreaResponse(sectorC, false, "test");
        assertEquals("0 verified crime reports found for this area", initialResp.emptyStateMessage());
        assertEquals(350, initialResp.fallbackRadiusMeters());

        // 2. Add a corroborated incident in parent Indrapuri (should appear in Tier 2, NOT Tier 1!)
        Incident parentIncident = new Incident();
        parentIncident.setLocality(parentIndrapuri);
        parentIncident.setCrimeType("THEFT");
        parentIncident.setIncidentDate(LocalDate.of(2026, 11, 15));
        parentIncident.setSourceType("NEWS");
        parentIncident.setPrimaryHeadline("Two-wheeler stolen in Indrapuri Bhopal");
        parentIncident.setDedupKey(MultiSourceNewsService.buildDedupKey(
                LocalDate.of(2026, 11, 15), parentIndrapuri.getId(), "THEFT"));
        parentIncident.setCorroborationCount(2);
        parentIncident.setVerificationStatus("CORROBORATED");
        parentIncident = incidentRepository.saveAndFlush(parentIncident);

        IncidentSource s1 = new IncidentSource();
        s1.setIncident(parentIncident);
        s1.setPublisher("Dainik Bhaskar");
        s1.setHeadline("इंद्रपुरी में बाइक चोरी");
        s1.setSourceUrl("https://example.org/bhaskar/1");
        s1.setPublishedDate(LocalDate.of(2026, 11, 15));
        incidentSourceRepository.saveAndFlush(s1);

        IncidentSource s2 = new IncidentSource();
        s2.setIncident(parentIncident);
        s2.setPublisher("Patrika");
        s2.setHeadline("Two-wheeler stolen in Indrapuri Bhopal");
        s2.setSourceUrl("https://example.org/patrika/1");
        s2.setPublishedDate(LocalDate.of(2026, 11, 15));
        incidentSourceRepository.saveAndFlush(s2);

        // 3. Add a review strictly to Sector C
        var review = areaService.addReview(new ReviewRequest(
                sectorC.getId(), "STREET_LIGHTING", "LATE_NIGHT", "Back lane near park needs brighter LED lights."
        ));
        areaService.voteReview(review.id(), "HELPFUL");
        areaService.voteReview(review.id(), "IMPROVED");

        AreaSearchResponse afterParentNews = areaService.buildAreaResponse(sectorC, false, "test");
        assertEquals(0, afterParentNews.tier1Incidents().size());
        assertEquals(1, afterParentNews.tier2NearbyIncidents().size());
        assertEquals("CORROBORATED", afterParentNews.tier2NearbyIncidents().get(0).verificationStatus());
        assertEquals(1, afterParentNews.tier1Reviews().size());
        assertEquals(1, afterParentNews.tier1Reviews().get(0).helpfulVotes());
        assertEquals(1, afterParentNews.tier1Reviews().get(0).improvedFlags());

        // 4. Add a Tier 1 incident in Sector C, then dispute it -> must be excluded from active category count
        Incident sectorIncident = new Incident();
        sectorIncident.setLocality(sectorC);
        sectorIncident.setCrimeType("ROBBERY");
        sectorIncident.setIncidentDate(LocalDate.of(2026, 11, 20));
        sectorIncident.setSourceType("NEWS");
        sectorIncident.setPrimaryHeadline("Phone looted near Indrapuri C Sector");
        sectorIncident.setDedupKey(MultiSourceNewsService.buildDedupKey(
                LocalDate.of(2026, 11, 20), sectorC.getId(), "ROBBERY"));
        sectorIncident.setCorroborationCount(1);
        sectorIncident.setVerificationStatus("SINGLE_SOURCE");
        sectorIncident = incidentRepository.saveAndFlush(sectorIncident);

        var disputedDto = areaService.disputeIncident(
                sectorIncident.getId(),
                new DisputeRequest("Wrong area / happened elsewhere", "Happened near BHEL gate, not Sector C.")
        );
        assertTrue(disputedDto.disputed());
        assertEquals("DISPUTED_BY_LOCALS", disputedDto.verificationStatus());

        AreaSearchResponse afterDispute = areaService.buildAreaResponse(sectorC, false, "test");
        assertEquals(0L, afterDispute.categoryCounts().get("ROBBERY"));
    }
}
