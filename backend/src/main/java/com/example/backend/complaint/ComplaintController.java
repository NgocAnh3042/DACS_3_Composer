package com.example.backend.complaint;

import com.example.backend.api.ApiEnvelope;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.complaint.ComplaintDtos.ComplaintDto;
import com.example.backend.complaint.ComplaintDtos.CreateComplaintResponse;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/complaints")
public class ComplaintController {
    private final ComplaintService service;

    public ComplaintController(ComplaintService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<ApiEnvelope<List<ComplaintDto>>> list(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String assignedTo,
            @RequestParam(required = false) String orderId,
            @RequestParam(required = false) String q) {
        return ResponseEntity.ok(ApiEnvelope.of(service.list(principal, status, category, assignedTo, orderId, q)));
    }

    @GetMapping("/{id:\\d+}")
    public ResponseEntity<ApiEnvelope<ComplaintDto>> getById(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @PathVariable long id) {
        return ResponseEntity.ok(ApiEnvelope.of(service.getById(principal, id)));
    }

    @PostMapping
    public ResponseEntity<CreateComplaintResponse> create(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        ComplaintService.CreateResult result = service.create(principal, body, idempotencyKey);
        return ResponseEntity.status(result.idempotentReplay() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(new CreateComplaintResponse(result.dto().id(), result.dto()));
    }

    @PatchMapping("/{id:\\d+}")
    public ResponseEntity<ApiEnvelope<ComplaintDto>> update(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @PathVariable long id,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(ApiEnvelope.of(service.update(principal, id, body)));
    }
}
