package com.safelocality.controller;

import com.safelocality.service.AreaIntelligenceService;
import com.safelocality.service.GeospatialService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AreaController.class)
class AreaControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private AreaIntelligenceService areaIntelligenceService;

    @MockBean
    private GeospatialService geospatialService;

    @Test
    void returnsBhopalDefaultCenterInPublicConfigWithoutAutoLoadingLocality() throws Exception {
        mockMvc.perform(get("/api/config/public"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultCenterLat").value(23.2599))
                .andExpect(jsonPath("$.defaultCenterLng").value(77.4126));
    }

    @Test
    void returns400ErrorWhenLocationCannotBeGeocodedAccurately() throws Exception {
        when(areaIntelligenceService.searchArea(eq("FakeUnknownPlace999"), any(), any(), any(), anyBoolean()))
                .thenThrow(new IllegalArgumentException("Could not geocode \"FakeUnknownPlace999\" accurately."));

        mockMvc.perform(get("/api/areas/search").param("q", "FakeUnknownPlace999"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Could not geocode \"FakeUnknownPlace999\" accurately."));
    }
}
