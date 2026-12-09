package com.safelocality.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NewsVerificationServiceTest {

    private final LocalityDictionary dictionary = new LocalityDictionary();
    private final NewsVerificationService service = new NewsVerificationService(dictionary);

    @Test
    void acceptsValidEnglishAndHindiCrimeReportsForTargetCityAndLocality() {
        var enRes = service.verifyLayer1(
                "Bike theft reported near Indrapuri C Sector in Bhopal",
                "Police registered an FIR after a motorcycle was stolen outside a hostel in Indrapuri, Bhopal.",
                "Indrapuri C Sector", "Indrapuri", "Bhopal"
        );
        assertTrue(enRes.accepted());
        assertEquals("THEFT", enRes.crimeType());

        var hiRes = service.verifyLayer1(
                "भोपाल के इंद्रपुरी में चेन झपटमारी की घटना",
                "इंद्रपुरी सेक्टर सी में शाम को बदमाशों ने महिला की चेन छीनी।",
                "Indrapuri C Sector", "Indrapuri", "Bhopal"
        );
        assertTrue(hiRes.accepted());
        assertEquals("SNATCHING", hiRes.crimeType());
    }

    @Test
    void rejectsHomonymCityLeaksAndNonCrimeArticles() {
        var dehradunLeak = service.verifyLayer1(
                "Chain snatching in Patel Nagar Dehradun",
                "Incident took place in Patel Nagar, Dehradun; police alert issued.",
                "Patel Nagar", null, "Bhopal"
        );
        assertFalse(dehradunLeak.accepted());

        var headlineMismatch = service.verifyLayer1(
                "Robbery reported in Ranchi Indrapuri market",
                "Earlier similar cases were discussed by Bhopal police.",
                "Indrapuri", null, "Bhopal"
        );
        assertFalse(headlineMismatch.accepted());

        var nonCrime = service.verifyLayer1(
                "Cleanliness survey conducted in Arera Colony Bhopal",
                "Residents participated in awareness drive about police helpline.",
                "Arera Colony", null, "Bhopal"
        );
        assertFalse(nonCrime.accepted());
    }

    @Test
    void extractsParentAreaForSubSectors() {
        assertEquals("Indrapuri", dictionary.extractParentArea("Indrapuri C Sector"));
        assertEquals("Arera Colony", dictionary.extractParentArea("Arera Colony E-7"));
        assertNull(dictionary.extractParentArea("Arera Colony"));
    }
}
