package org.egov.campaignconnector.destination;

import org.egov.campaignconnector.config.ConfigException;
import org.egov.campaignconnector.config.ConnectorProperties;
import org.egov.campaignconnector.config.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/** Logins come from the environment only: {@code <credentials>_TOKEN}, or _USERNAME and _PASSWORD. */
@Component
public class TargetHttpFactory {

    private final Environment environment;
    private final ConnectorProperties props;

    public TargetHttpFactory(Environment environment, ConnectorProperties props) {
        this.environment = environment;
        this.props = props;
    }

    /**
     * @param tokenHeader header that carries the token
     * @param tokenPrefix what stands before the token, e.g. "Bearer "
     */
    public TargetHttp open(String name, Profile.Destination target, String tokenHeader, String tokenPrefix, Map<String, String> headers) {
        String prefix = target.credentials();
        String token = environment.getProperty(prefix + "_TOKEN", "");
        String username = environment.getProperty(prefix + "_USERNAME", ""), password = environment.getProperty(prefix + "_PASSWORD", "");
        if (token.isEmpty() && (username.isEmpty() || password.isEmpty())) {
            throw new ConfigException("no " + name + " login: set " + prefix + "_TOKEN, or " + prefix + "_USERNAME and " + prefix + "_PASSWORD");
        }
        Map<String, String> all = new LinkedHashMap<>(headers);
        if (!token.isEmpty()) all.put(tokenHeader, tokenPrefix + token);
        else all.put(HttpHeaders.AUTHORIZATION, "Basic " + Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8)));
        return new TargetHttp(name, target.baseUrl(), all, props.send());
    }
}
