package org.egov.workerregistry.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BankAccountLengthConfigTest {

    @Test
    void usesDefaultWhenNoOverrides() {
        BankAccountLengthConfig config = new BankAccountLengthConfig(10, "");
        assertEquals(10, config.getLength("gabon"));
    }

    @Test
    void usesTenantOverride() {
        BankAccountLengthConfig config = new BankAccountLengthConfig(10, "gabon:9");
        assertEquals(9, config.getLength("gabon"));
    }

    @Test
    void otherTenantsKeepDefault() {
        BankAccountLengthConfig config = new BankAccountLengthConfig(10, "gabon:9");
        assertEquals(10, config.getLength("ba"));
    }

    @Test
    void cityTenantFallsBackToStateLevelOverride() {
        BankAccountLengthConfig config = new BankAccountLengthConfig(10, "gabon:9");
        assertEquals(9, config.getLength("gabon.libreville"));
    }

    @Test
    void exactCityOverrideWinsOverStateLevel() {
        BankAccountLengthConfig config = new BankAccountLengthConfig(10, "gabon:9,gabon.libreville:12");
        assertEquals(12, config.getLength("gabon.libreville"));
    }

    @Test
    void matchingIgnoresCaseAndWhitespace() {
        BankAccountLengthConfig config = new BankAccountLengthConfig(10, " Gabon : 9 ");
        assertEquals(9, config.getLength("GABON"));
    }

    @Test
    void parsesMultipleOverrides() {
        BankAccountLengthConfig config = new BankAccountLengthConfig(10, "gabon:9,xx:12");
        assertEquals(9, config.getLength("gabon"));
        assertEquals(12, config.getLength("xx"));
    }

    @Test
    void skipsMalformedEntriesAndKeepsValidOnes() {
        BankAccountLengthConfig config = new BankAccountLengthConfig(10, "gabon:nine,xx,yy:0,zz:12");
        assertEquals(10, config.getLength("gabon"));
        assertEquals(10, config.getLength("xx"));
        assertEquals(10, config.getLength("yy"));
        assertEquals(12, config.getLength("zz"));
    }

    @Test
    void nullOrBlankTenantUsesDefault() {
        BankAccountLengthConfig config = new BankAccountLengthConfig(10, "gabon:9");
        assertEquals(10, config.getLength(null));
        assertEquals(10, config.getLength(" "));
    }
}
