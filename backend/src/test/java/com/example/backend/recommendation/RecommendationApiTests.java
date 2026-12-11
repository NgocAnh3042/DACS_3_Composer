package com.example.backend.recommendation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.backend.auth.FirebaseTokenVerifier;
import com.example.backend.user.UserAccountRepository;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RecommendationApiTests {
    private static final String CUSTOMER = "cust-token";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired UserAccountRepository users;
    @Autowired RecommendationService recommendationService;
    @MockitoBean FirebaseTokenVerifier verifier;

    @BeforeEach
    void seed() {
        users.evictAll();
        recommendationService.invalidateUserCache(2L);
        for (String table : new String[] {
                "user_device_tokens", "user_search_history", "user_recommendation_preferences",
                "order_items", "orders", "dishes", "platform_categories", "menu_categories",
                "stores", "merchants", "users"
        }) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("INSERT INTO users(id,firebase_uid,name,email,role,status) VALUES"
                + "(2,'uid-cust','Khách A','cust@test.invalid','customer','active'),"
                + "(3,'uid-seller','Chủ quán','seller@test.invalid','seller','active')");
        jdbc.update("INSERT INTO merchants(id,owner_user_id,brand_name,status) VALUES(10,3,'Bếp Xanh','active')");
        jdbc.update("INSERT INTO stores(id,merchant_id,name,is_open,status) VALUES(10,10,'Bếp Xanh',TRUE,'active')");
        jdbc.update("INSERT INTO menu_categories(id,store_id,name) VALUES(30,10,'Trà sữa'),(31,10,'Cơm')");
        jdbc.update("INSERT INTO dishes(id,store_id,menu_category_id,name,description,price,is_available,rating_avg) VALUES"
                + "(100,10,30,'Trà Sữa Trân Châu','Đường đen',35000,TRUE,4.8),"
                + "(101,10,31,'Cơm Tấm Sườn','Nước mắm',45000,TRUE,4.5)");

        when(verifier.verify(CUSTOMER)).thenReturn(new FirebaseTokenVerifier.FirebaseClaims(
                "uid-cust", Map.of("email", "cust@test.invalid")));
    }

    @Test
    void searchHistoryValidatesFiltersSensitiveAndDeduplicates() throws Exception {
        mvc.perform(post("/api/search/history").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"query\":\"a\"}"))
                .andExpect(status().isUnprocessableEntity());

        mvc.perform(post("/api/search/history").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"query\":\"test@gmail.com\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.recorded").value(false))
                .andExpect(jsonPath("$.data.reason").value("sensitive_query_skipped"));

        MvcResult first = mvc.perform(post("/api/search/history").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"query\":\"Trà   Sữa!\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.recorded").value(true))
                .andExpect(jsonPath("$.data.normalizedQuery").value("tra sua"))
                .andReturn();
        String itemId = json.readTree(first.getResponse().getContentAsString()).at("/data/id").stringValue();

        mvc.perform(post("/api/search/history").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"query\":\"trà sữa\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reason").value("deduplicated"));

        mvc.perform(get("/api/search/history").header("Authorization", "Bearer " + CUSTOMER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));

        mvc.perform(delete("/api/search/history/" + itemId).header("Authorization", "Bearer " + CUSTOMER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(true));

        mvc.perform(post("/api/search/history").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"query\":\"cơm tấm\"}"))
                .andExpect(status().isCreated());
        mvc.perform(delete("/api/search/history").header("Authorization", "Bearer " + CUSTOMER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(1));
    }

    @Test
    void recommendationsPersonalizeAndRespectPrivacyPreferences() throws Exception {
        mvc.perform(get("/api/recommendations/personalized").header("Authorization", "Bearer " + CUSTOMER))
                .andExpect(status().isOk())
                .andExpect(header().exists("Server-Timing"))
                .andExpect(jsonPath("$.type").value("popular"))
                .andExpect(jsonPath("$.data.length()").value(2));

        mvc.perform(post("/api/search/history").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"query\":\"trà sữa\"}"))
                .andExpect(status().isCreated());

        MvcResult rec = mvc.perform(get("/api/recommendations/personalized?limit=5")
                        .header("Authorization", "Bearer " + CUSTOMER))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode recNode = json.readTree(rec.getResponse().getContentAsString());
        assertEquals("personalized", recNode.get("type").stringValue());
        assertEquals("100", recNode.at("/data/0/id").stringValue());
        assertTrue(recNode.at("/data/0/score").doubleValue() > 0.0);

        mvc.perform(patch("/api/recommendations/preferences").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"retentionDays\":3}"))
                .andExpect(status().isUnprocessableEntity());

        mvc.perform(patch("/api/recommendations/preferences").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"searchPersonalizationEnabled\":false,\"retentionDays\":30}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.searchPersonalizationEnabled").value(false))
                .andExpect(jsonPath("$.data.retentionDays").value(30));

        mvc.perform(get("/api/recommendations/personalized").header("Authorization", "Bearer " + CUSTOMER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("popular"));
    }

    @Test
    void deviceTokenCanBeRegisteredAndUnregisteredViaPostAndDelete() throws Exception {
        mvc.perform(post("/api/device-tokens").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"token\":\"fcm-tok-1\",\"platform\":\"android\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        mvc.perform(post("/api/device-tokens").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"token\":\"fcm-tok-2\",\"platform\":\"android\"}"))
                .andExpect(status().isOk());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM user_device_tokens WHERE user_id=2", Integer.class));

        mvc.perform(post("/api/device-tokens/unregister").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"token\":\"fcm-tok-1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM user_device_tokens WHERE user_id=2", Integer.class));

        mvc.perform(delete("/api/device-tokens").header("Authorization", "Bearer " + CUSTOMER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM user_device_tokens WHERE user_id=2", Integer.class));
    }
}
