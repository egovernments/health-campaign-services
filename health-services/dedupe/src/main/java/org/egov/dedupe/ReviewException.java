package org.egov.dedupe;

import org.springframework.http.HttpStatus;

/** A review request that the service refuses. */
class ReviewException extends RuntimeException {
    final HttpStatus status;
    final String code;

    ReviewException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }
}
