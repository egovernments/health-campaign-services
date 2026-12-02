package org.egov.common.models.user;

import lombok.Getter;

import java.io.Serial;

public class InvalidUserUpdateException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 580361940613077431L;
    @Getter
    private User user;

    public InvalidUserUpdateException(User user) {
        this.user = user;
    }

}
