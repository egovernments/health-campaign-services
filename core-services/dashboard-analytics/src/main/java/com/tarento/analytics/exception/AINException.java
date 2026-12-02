package com.tarento.analytics.exception;

import java.io.Serial;

public class AINException extends Exception{


	//TODO- wrapped up with other exceptions.
	@Serial
	private static final long serialVersionUID = 1L;

	String errorCode;
	
	String errorMessage;

	public AINException(String errorCode, String errorMessage) {
		this.errorCode= errorCode;
		this.errorMessage = errorMessage;
	}

	public String getErrorCode() {
		return errorCode;
	}

	
	public String getErrorMessage() {
		return errorMessage;
	}


	
}
