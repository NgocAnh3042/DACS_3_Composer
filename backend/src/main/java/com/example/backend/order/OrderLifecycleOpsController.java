package com.example.backend.order;

import com.example.backend.api.ApiEnvelope;
import com.example.backend.auth.FirebasePrincipal;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * Controller bổ sung các thao tác vòng đời đơn hàng còn thiếu từ bản PHP:
 * - POST /api/orders/{id}/handover
 * - PATCH|PUT|POST /api/orders/{id}/prep-time
 * - GET|POST /api/orders/{id}/reorder-preview
 */
@RestController
@RequestMapping("/api/orders/{id:\\d+}")
public class OrderLifecycleOpsController {
    private final OrderLifecycleOpsService service;

    public OrderLifecycleOpsController(OrderLifecycleOpsService service) {
        this.service = service;
    }

    @PostMapping("/handover")
    public ResponseEntity<Map<String, Object>> handover(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(service.confirmMerchantHandover(p, id, body));
    }

    @RequestMapping(value = "/prep-time", method = {RequestMethod.PATCH, RequestMethod.PUT, RequestMethod.POST})
    public ResponseEntity<Map<String, Object>> prepTime(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(service.updateOrderPrepTime(p, id, body));
    }

    @RequestMapping(value = "/reorder-preview", method = {RequestMethod.GET, RequestMethod.POST})
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> reorderPreview(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id) {
        return ResponseEntity.ok(ApiEnvelope.of(service.previewReorder(p, id)));
    }
}
