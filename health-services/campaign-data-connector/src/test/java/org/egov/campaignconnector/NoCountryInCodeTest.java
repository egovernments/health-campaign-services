package org.egov.campaignconnector;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** The promise of this service: whatever belongs to a country, a project type or a table is config, never Java. */
class NoCountryInCodeTest {

    private static final Pattern FORBIDDEN = Pattern.compile("(?i)gabon|togo|chad|mozambique|nigeria|\\bllin\\b|bednet|\\bitn\\b|\\bsmc\\b|malaria|spaq"
            + "|household|\\bnets\\b|facility_|\\bdm_|_entity|level_(one|two|three|four|five|six|seven|eight|nine)"
            + "|administration_|campaign_field_test|analytics\\.");

    @Test
    void javaNamesNoCountryProjectTypeOrTable() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            List<String> found = files.filter(f -> f.toString().endsWith(".java")).flatMap(f -> {
                try {
                    return Files.readAllLines(f).stream().filter(l -> FORBIDDEN.matcher(l).find()).map(l -> f.getFileName() + ": " + l.strip());
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }).toList();
            assertThat(found).isEmpty();
        }
    }

    @Test
    void onlyATargetsOwnPackageKnowsIt() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            assertThat(files.filter(f -> f.toString().endsWith(".java") && !f.toString().contains("/dhis2/") && !f.toString().contains("/rest/")).filter(f -> {
                try {
                    String code = Files.readString(f);
                    return code.contains("import org.egov.campaignconnector.dhis2.") || code.contains("import org.egov.campaignconnector.rest.");
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            })).isEmpty();
        }
    }
}
