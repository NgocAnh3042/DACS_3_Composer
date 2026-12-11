package com.example.backend.review;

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
class ReviewFavoriteApiTests {
    private static final String CUSTOMER = "cust-token", OTHER_CUST = "other-cust-token",
            SELLER = "seller-token", OTHER_SELLER = "other-seller-token",
            DRIVER = "driver-token", ADMIN = "admin-token";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired UserAccountRepository users;
    @MockitoBean FirebaseTokenVerifier verifier;

    @BeforeEach
    void seed() {
        users.evictAll();
        for (String table : new String[] {
                "dish_reviews", "reviews", "favorites", "store_opening_hours",
                "deliveries", "drivers", "order_items", "orders",
                "dishes", "menu_categories", "store_staff", "stores", "merchants", "users"
        }) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("INSERT INTO users(id,firebase_uid,name,email,role,status) VALUES"
                + "(1,'uid-admin','Admin','admin@test.invalid','admin','active'),"
                + "(2,'uid-cust','Khách A','cust@test.invalid','customer','active'),"
                + "(3,'uid-other-cust','Khách B','other@test.invalid','customer','active'),"
                + "(4,'uid-seller','Chủ quán','seller@test.invalid','seller','active'),"
                + "(5,'uid-other-seller','Chủ quán 2','seller2@test.invalid','seller','active'),"
                + "(6,'uid-driver','Tài xế','driver@test.invalid','driver','active')");
        jdbc.update("INSERT INTO merchants(id,owner_user_id,brand_name) VALUES(10,4,'Bếp Xanh'),(20,5,'Quán Ẩn')");
        jdbc.update("INSERT INTO stores(id,merchant_id,name,address_line,latitude,longitude,is_open,status,avg_prep_minutes,open_time,close_time) VALUES"
                + "(10,10,'Bếp Xanh','1 Đường A',10.0,106.0,TRUE,'active',20,'08:00:00','22:00:00'),"
                + "(20,20,'Quán Khóa','2 Đường B',10.0,106.0,FALSE,'paused',15,'08:00:00','22:00:00')");
        jdbc.update("INSERT INTO menu_categories(id,store_id,name) VALUES(30,10,'Món chính')");
        jdbc.update("INSERT INTO dishes(id,store_id,menu_category_id,name,price,is_available) VALUES"
                + "(100,10,30,'Phở Bò',50000,TRUE),(101,10,30,'Bún Bò',45000,TRUE)");
        jdbc.update("INSERT INTO drivers(id,user_id,vehicle_type,work_status) VALUES(50,6,'motorbike','online')");

        jdbc.update("INSERT INTO orders(id,code,customer_id,store_id,status,receiver_name,receiver_phone,delivery_address,subtotal,delivery_fee,total_amount,payment_method,payment_status) VALUES"
                + "(1001,'FH1001',2,10,'completed','Khách A','0901','Addr',95000,15000,110000,'cash','pending'),"
                + "(1002,'FH1002',2,10,'shipping','Khách A','0901','Addr',50000,15000,65000,'cash','pending')");
        jdbc.update("INSERT INTO order_items(id,order_id,dish_id,dish_name,unit_price,quantity,line_total) VALUES"
                + "(1,1001,100,'Phở Bò',50000,1,50000),(2,1001,101,'Bún Bò',45000,1,45000),(3,1002,100,'Phở Bò',50000,1,50000)");
        jdbc.update("INSERT INTO deliveries(id,order_id,driver_id,status) VALUES(70,1001,50,'delivered')");

        when(verifier.verify(CUSTOMER)).thenReturn(claims("uid-cust"));
        when(verifier.verify(OTHER_CUST)).thenReturn(claims("uid-other-cust"));
        when(verifier.verify(SELLER)).thenReturn(claims("uid-seller"));
        when(verifier.verify(OTHER_SELLER)).thenReturn(claims("uid-other-seller"));
        when(verifier.verify(DRIVER)).thenReturn(claims("uid-driver"));
        when(verifier.verify(ADMIN)).thenReturn(claims("uid-admin"));
    }

    @Test
    void favoritesAddListRemoveAndRejectInactiveStore() throws Exception {
        mvc.perform(post("/api/favorites").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"restaurantId\":10}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isFavorite").value(true));

        mvc.perform(post("/api/favorites").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"restaurantId\":20}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STORE_INACTIVE"));

        MvcResult list = mvc.perform(get("/api/favorites?lat=10.0&lng=106.0").header("Authorization", "Bearer " + CUSTOMER))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode data = json.readTree(list.getResponse().getContentAsString()).get("data");
        assertEquals(1, data.size());
        assertEquals("Bếp Xanh", data.get(0).get("name").stringValue());

        mvc.perform(delete("/api/favorites/10").header("Authorization", "Bearer " + CUSTOMER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isFavorite").value(false));
    }

    @Test
    void dishReviewsRequireCompletedOrderPreventDuplicatesAndUpdateAverages() throws Exception {
        mvc.perform(get("/api/dishes/100/reviews").header("Authorization", "Bearer " + CUSTOMER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.canReview").value(true))
                .andExpect(jsonPath("$.data.eligibleOrders.length()").value(1));

        mvc.perform(get("/api/dishes/100/reviews").header("Authorization", "Bearer " + OTHER_CUST))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.canReview").value(false));

        mvc.perform(post("/api/dishes/100/reviews").header("Authorization", "Bearer " + OTHER_CUST)
                        .contentType("application/json").content("{\"rating\":5,\"comment\":\"Ngon\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("DISH_NOT_RECEIVED_YET"));

        MvcResult created = mvc.perform(post("/api/dishes/100/reviews").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json")
                        .content("{\"rating\":5,\"comment\":\"Rất ngon\",\"images\":[\"https://cdn.example.test/pho.jpg\"]}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode cNode = json.readTree(created.getResponse().getContentAsString());
        assertEquals(5.0, cNode.get("dishRatingAvg").doubleValue(), 0.01);
        assertEquals(5.0, cNode.get("storeRatingAvg").doubleValue(), 0.01);

        mvc.perform(post("/api/dishes/100/reviews").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"rating\":4}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALL_COMPLETED_ORDERS_REVIEWED"));

        String reviewId = cNode.get("id").stringValue();
        mvc.perform(patch("/api/dishes/100/reviews/" + reviewId).header("Authorization", "Bearer " + OTHER_SELLER)
                        .contentType("application/json").content("{\"sellerReply\":\"Cảm ơn\"}"))
                .andExpect(status().isForbidden());

        mvc.perform(patch("/api/dishes/100/reviews/" + reviewId).header("Authorization", "Bearer " + SELLER)
                        .contentType("application/json").content("{\"sellerReply\":\"Cảm ơn bạn đã ủng hộ!\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sellerReply").value("Cảm ơn bạn đã ủng hộ!"));

        mvc.perform(patch("/api/reviews/" + reviewId).header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json")
                        .content("{\"reviewType\":\"DISH\",\"moderationStatus\":\"hidden\",\"moderationNote\":\"Spam nội dung\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.moderationStatus").value("HIDDEN"));

        assertEquals(0.0, jdbc.queryForObject("SELECT rating_avg FROM dishes WHERE id=100", Double.class), 0.01);
        assertEquals(0, jdbc.queryForObject("SELECT rating_count FROM stores WHERE id=10", Integer.class));
    }

    @Test
    void orderReviewUpdatesStoreDishAndDriverFeedsSeparately() throws Exception {
        mvc.perform(post("/api/reviews").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json")
                        .content("{\"orderId\":1002,\"storeRating\":5,\"comment\":\"Chưa giao\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_COMPLETED"));

        String payload = """
                {
                  "orderId": 1001,
                  "storeComment": "Đồ ăn nóng hổi",
                  "driverRating": 4,
                  "driverComment": "Giao nhanh",
                  "dishRatings": [
                    {"dishId": 100, "rating": 5, "comment": "Phở đậm đà"},
                    {"dishId": 101, "rating": 3, "comment": "Hơi nhạt"}
                  ]
                }
                """;
        mvc.perform(post("/api/reviews").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.dishReviewsCount").value(2))
                .andExpect(jsonPath("$.storeRatingAvg").value(4.0))
                .andExpect(jsonPath("$.driverRatingAvg").value(4.0));

        MvcResult drvList = mvc.perform(get("/api/reviews?scope=driver").header("Authorization", "Bearer " + DRIVER))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode drvData = json.readTree(drvList.getResponse().getContentAsString()).get("data");
        assertEquals(1, drvData.size());
        assertEquals("Giao nhanh", drvData.get(0).get("driverComment").stringValue());

        mvc.perform(get("/api/reviews?scope=driver&driverId=999").header("Authorization", "Bearer " + DRIVER))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("DRIVER_FORBIDDEN"));
    }

    private FirebaseTokenVerifier.FirebaseClaims claims(String uid) {
        return new FirebaseTokenVerifier.FirebaseClaims(uid, Map.of("email", uid + "@test.invalid"));
    }
}
