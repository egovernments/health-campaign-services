package org.egov.dedupe;

/** A call to an HCM service failed. The message never holds record values. */
class HcmException extends RuntimeException {
    HcmException(String message) {
        super(message);
    }
}
