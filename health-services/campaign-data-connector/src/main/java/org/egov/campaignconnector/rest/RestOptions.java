package org.egov.campaignconnector.rest;

import java.util.Map;

/**
 * {@code target.options} of a REST target: the request format of a system that takes JSON.
 *
 * @param testSend    checks the values without saving them; left out = no test send
 * @param undo        removes the values, gets the same body as send; left out = can't be undone
 * @param check       tried by the profile check; left out = nothing to try
 * @param body        the whole request; {items} = list of values, {item} = one request per value. Left out = just the list
 * @param item        one value
 * @param accepted    what the answer must say; left out = any 2xx status is fine
 * @param problems    where the answer lists rejected values, e.g. result.errors
 * @param tokenHeader header of a token login, normally Authorization
 * @param tokenPrefix what stands before the token, normally "Bearer "
 */
record RestOptions(Request send, Request testSend, Request undo, Request check, Object body, Map<String, Object> item,
                   Accepted accepted, String problems, Map<String, String> headers, String tokenHeader, String tokenPrefix) {

    record Request(String method, String path) {}

    record Accepted(String field, String equals) {}
}
