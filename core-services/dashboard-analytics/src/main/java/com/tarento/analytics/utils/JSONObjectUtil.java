package com.tarento.analytics.utils;
import org.springframework.beans.factory.annotation.Autowired;

import tools.jackson.databind.ObjectMapper;

import com.google.gson.Gson;

public class JSONObjectUtil {
	@Autowired
	public ObjectMapper mapper;
	@Autowired
	public Gson gson;


	/**
	 * @return
	 */
	public static String getJsonString(ObjectMapper objectMapper,Object object) {
		if(objectMapper != null){
			return  objectMapper.writeValueAsString(object);
		}
		return null;
	}

	public ObjectMapper getMapper() {
		return mapper;
	}

	public void setObjectMapper(ObjectMapper objectMapper){
		mapper=objectMapper;
	}

	public Gson getGson() {
		return gson;
	}

	public void setGson(Gson gsonn)
	{
		gson = gsonn;
	}
}
