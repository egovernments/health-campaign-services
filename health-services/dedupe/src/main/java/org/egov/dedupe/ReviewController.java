package org.egov.dedupe;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.egov.dedupe.LinkRepository.Status;
import org.egov.dedupe.ReviewService.Action;
import org.egov.dedupe.ReviewService.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The API of the review screen. The HCM gateway checks the token and fills RequestInfo.userInfo. */
@RestController
@RequestMapping("/v1/link")
class ReviewController {
    record RequestInfo(UserInfo userInfo) {
    }

    record UserInfo(String uuid, String tenantId, List<Role> roles) {
    }

    record Role(String code) {
    }

    record SearchRequest(@JsonProperty("RequestInfo") RequestInfo requestInfo,
                         Status status, Integer limit, Integer offset) {
    }

    record DecideRequest(@JsonProperty("RequestInfo") RequestInfo requestInfo,
                         UUID linkId, List<UUID> linkIds, Action action, String note) {
    }

    private static final int MAX_LINKS = 100;

    private final ReviewService service;

    ReviewController(ReviewService service) {
        this.service = service;
    }

    @PostMapping("/_search")
    Page search(@RequestBody SearchRequest request) {
        return service.search(user(request.requestInfo()),
                request.status() == null ? Status.PROPOSED : request.status(),
                request.limit() == null ? 20 : Math.max(1, Math.min(request.limit(), MAX_LINKS)),
                request.offset() == null ? 0 : Math.max(0, request.offset()));
    }

    /** One link in linkId, or many in linkIds. With linkIds, each link has its own result. */
    @PostMapping("/_decide")
    ResponseEntity<Map<String, Object>> decide(@RequestBody DecideRequest request) {
        List<UUID> many = request.linkIds();
        if (request.action() == null || (request.linkId() == null) == (many == null)) {
            throw new ReviewException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "action and one of linkId or linkIds are required");
        }
        if (many != null) {
            if (many.isEmpty() || many.size() > MAX_LINKS || many.stream().anyMatch(Objects::isNull)) {
                throw new ReviewException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "linkIds needs 1 to " + MAX_LINKS + " ids");
            }
            return ResponseEntity.accepted().body(Map.of("Results",
                    service.decideAll(user(request.requestInfo()), many, request.action(), request.note())));
        }
        Status status = service.decide(user(request.requestInfo()), request.linkId(), request.action(), request.note());
        return ResponseEntity.accepted().body(Map.of("linkId", request.linkId(), "status", status));
    }

    private static UserInfo user(RequestInfo info) {
        if (info == null || info.userInfo() == null || info.userInfo().uuid() == null || info.userInfo().tenantId() == null) {
            throw new ReviewException(HttpStatus.UNAUTHORIZED, "NO_USER", "The request has no signed-in user");
        }
        return info.userInfo();
    }

    @ExceptionHandler
    ResponseEntity<Map<String, Object>> refused(ReviewException e) {
        return error(e.status, e.code, e.getMessage());
    }

    @ExceptionHandler
    ResponseEntity<Map<String, Object>> unreadable(HttpMessageNotReadableException e) {
        return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "The request body is not valid");
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(Map.of("Errors", List.of(Map.of("code", code, "message", message))));
    }
}
