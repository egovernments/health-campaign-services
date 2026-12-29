package org.egov.campaignconnector.destination;

/** The outside system couldn't be reached or refused the whole request. */
public class TargetException extends RuntimeException {

    private final boolean login;

    /** @param login the login or its rights are wrong, so no other request will work either */
    public TargetException(String message, boolean login, Throwable cause) {
        super(message, cause);
        this.login = login;
    }

    public boolean isLogin() {
        return login;
    }
}
