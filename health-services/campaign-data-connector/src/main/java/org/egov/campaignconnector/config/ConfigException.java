package org.egov.campaignconnector.config;

/** A mistake in a config file. The message names the entry; the loader adds the file. */
public class ConfigException extends RuntimeException {

    public ConfigException(String message) {
        super(message);
    }
}
