package org.egov.common.models.user;

import lombok.Getter;

import java.io.Serial;

@Getter
public class InvalidUserCreateException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = -761312648494992125L;
    private User user;

    public InvalidUserCreateException(User user) {
        this.user = user;
    }

}

