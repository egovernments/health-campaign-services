package com.tarento.analytics.handler;

import tools.jackson.databind.node.ObjectNode;

public interface IPostResponseHandler {


    /**
     * Intecepts the response tree
     * @param responseNode
     */
    public void postResponse(ObjectNode responseNode);


}
