package org.egov.campaignconnector.web;

import org.egov.campaignconnector.config.ConfigException;
import org.egov.campaignconnector.run.RunService.NotAllowedException;
import org.egov.campaignconnector.run.RunStore.BusyException;
import org.egov.campaignconnector.source.ClickHouseClient.ClickHouseException;
import org.egov.campaignconnector.destination.TargetException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.List;
import java.util.Map;

/** Errors in the shape other DIGIT services use. */
@RestControllerAdvice
public class ApiErrors {

    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    static class NotFoundException extends RuntimeException {
        NotFoundException(String message) {
            super(message);
        }
    }

    static class BadRequestException extends RuntimeException {
        BadRequestException(String message) {
            super(message);
        }
    }

    @ExceptionHandler({NotFoundException.class, BadRequestException.class, BusyException.class, NotAllowedException.class,
            ConfigException.class, ClickHouseException.class, TargetException.class})
    ResponseEntity<Object> handle(RuntimeException e) {
        return switch (e) {
            case NotFoundException x -> error(HttpStatus.NOT_FOUND, "NOT_FOUND", x);
            case BadRequestException x -> error(HttpStatus.BAD_REQUEST, "BAD_REQUEST", x);
            case BusyException x -> error(HttpStatus.CONFLICT, "ALREADY_RUNNING", x);
            case NotAllowedException x -> error(HttpStatus.CONFLICT, "NOT_ALLOWED", x);
            case ConfigException x -> error(HttpStatus.CONFLICT, "CONFIG_ERROR", x);
            case ClickHouseException x -> error(HttpStatus.BAD_GATEWAY, "CLICKHOUSE_ERROR", x);
            default -> error(HttpStatus.BAD_GATEWAY, "TARGET_ERROR", e);
        };
    }

    /** What Spring refuses itself, such as a missing header or an unknown mode, and everything nobody expected. */
    @ExceptionHandler(Exception.class)
    ResponseEntity<Object> other(Exception e) {
        if (e instanceof HttpMessageNotReadableException) return error(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "the request body can't be read, or holds an unknown value");
        if (e instanceof TypeMismatchException x) return error(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "'" + x.getValue() + "' is not allowed here");
        if (e instanceof ErrorResponse x) {
            HttpStatus status = HttpStatus.valueOf(x.getStatusCode().value());
            return ResponseEntity.status(status).headers(x.getHeaders()).body(error(status, status.name(), String.valueOf(x.getBody().getDetail())).getBody());
        }
        log.error("Request failed", e);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "something went wrong, see the log of the service");
    }

    private static ResponseEntity<Object> error(HttpStatus status, String code, RuntimeException e) {
        return error(status, code, e.getMessage());
    }

    private static ResponseEntity<Object> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(Map.of("Errors", List.of(Map.of("code", code, "message", message))));
    }
}
