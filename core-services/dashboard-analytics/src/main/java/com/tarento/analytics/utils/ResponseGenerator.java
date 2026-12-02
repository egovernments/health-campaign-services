package com.tarento.analytics.utils;


import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

public class ResponseGenerator {


	private static ObjectMapper objectMapper = JsonMapper.builder().configureForJackson2().build();

    public static String failureResponse(){
	ObjectNode response = objectMapper.createObjectNode();
	response.put(JsonKey.STATUS_CODE, ResponseCode.FAILURE.getErrorCode());
	response.put(JsonKey.STATUS_MESSAGE,
		ResponseCode.FAILURE.getErrorMessage());
	response.put(JsonKey.ERROR_MESSAGE,
		ResponseCode.FAILURE.getErrorMessage());
	return JSONObjectUtil.getJsonString(objectMapper,response);
    }
    
    
    public static String failureResponse(String message){
        ObjectNode actualResponse = objectMapper.createObjectNode();

    	ObjectNode response = objectMapper.createObjectNode();
    	response.put(JsonKey.STATUS_CODE, ResponseCode.FAILURE.getErrorCode());
    	response.put(JsonKey.STATUS_MESSAGE,
    		ResponseCode.FAILURE.getErrorMessage());
    	response.put(JsonKey.ERROR_MESSAGE,message);
        actualResponse.putPOJO(JsonKey.STATUS,response);

    	return JSONObjectUtil.getJsonString(objectMapper,actualResponse);
        }

    public static String failureResponse(String errorCode, String message){
        ObjectNode actualResponse = objectMapper.createObjectNode();

    	ObjectNode response = objectMapper.createObjectNode();
    	response.put(errorCode, message);
    	response.put(JsonKey.STATUS_MESSAGE,
    			message);
    	response.put(JsonKey.ERROR_MESSAGE,message);
        actualResponse.putPOJO(JsonKey.STATUS,response);

    	return JSONObjectUtil.getJsonString(objectMapper,actualResponse);
    }

	public static String successResponse(Object obj) {
		ObjectNode actualResponse = objectMapper.createObjectNode();

		ObjectNode response = objectMapper.createObjectNode();
		response.put(JsonKey.STATUS_CODE, ResponseCode.Success.getErrorCode());
		response.put(JsonKey.STATUS_MESSAGE, ResponseCode.Success.getErrorMessage());
		response.put(JsonKey.ERROR_MESSAGE, "");
		actualResponse.putPOJO(JsonKey.STATUS,response);
		if (obj != null) {
			actualResponse.putPOJO(JsonKey.RESPONSE_DATA, obj);
		}

		return JSONObjectUtil.getJsonString(objectMapper,actualResponse);
	}

	/**
     * this method will crate success response and send to controller.
     *
     * @return ObjectNode object.
     */
    public static String successResponse(String message){
    ObjectNode actualResponse = objectMapper.createObjectNode();
	ObjectNode response = objectMapper.createObjectNode();
	response.put(JsonKey.STATUS_CODE, ResponseCode.Success.getErrorCode());
	response.put(JsonKey.STATUS_MESSAGE,
		ResponseCode.Success.getErrorMessage());
	//response.put(JsonKey.SUCCESS_MESSAGE, message);
    actualResponse.putPOJO(JsonKey.STATUS,response);
    response.put(JsonKey.ERROR_MESSAGE, "");
		actualResponse.putPOJO(JsonKey.STATUS,response);
		if (message != null) {
			actualResponse.putPOJO(JsonKey.RESPONSE_DATA, message);
		}

	return JSONObjectUtil.getJsonString(objectMapper,actualResponse);
    }
}
