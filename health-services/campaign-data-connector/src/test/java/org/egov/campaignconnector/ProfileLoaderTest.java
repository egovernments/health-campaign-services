package org.egov.campaignconnector;

import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.config.ProfileLoader;
import org.egov.campaignconnector.config.TargetCheck;
import org.egov.campaignconnector.dhis2.Dhis2TargetFactory;
import org.egov.campaignconnector.rest.RestTargetFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class ProfileLoaderTest {

    static final Path CONFIG = Path.of("src/test/resources/config");

    private static final Map<String, TargetCheck> TARGETS =
            Map.of("DHIS2", new Dhis2TargetFactory(null), "REST", new RestTargetFactory(null));

    @TempDir
    Path temp;

    public static Profile profile(String folder) {
        ProfileLoader.Result result = ProfileLoader.load(folder, CONFIG.resolve("packs"),
                CONFIG.resolve("campaigns/" + folder), s -> s.replace("${TEST_DHIS2_URL}", "http://dhis2"), TARGETS);
        assertThat(result.problems()).isEmpty();
        return result.profile();
    }

    @Test
    void aCampaignChangesOnlyWhatDiffersFromThePack() {
        Profile two = profile("two");
        assertThat(two.indicators().keySet()).containsExactly("VISITS", "VISITED_PEOPLE", "DOSES");
        assertThat(two.indicators().get("DOSES").filter()).hasToString("{not={result=OK}}");
        assertThat(two.indicators().get("DOSES").measure().field()).isEqualTo("doses");
        assertThat(two.schedule().when()).isEqualTo(Profile.When.MANUAL);
    }

    @Test
    void onlyChosenIndicatorsAreCountedAndWhatTheirRulesNeed() {
        Profile one = profile("one"), five = profile("five");
        assertThat(one.indicators().keySet()).containsExactly("VISITS", "VISITED_PEOPLE", "DOSES", "NEW_PEOPLE");
        // five sends only VISITS; the rule on VISITS also needs VISITED_PEOPLE
        assertThat(five.codes().keySet()).containsExactly("VISITS");
        assertThat(five.indicators().keySet()).containsExactly("VISITS", "VISITED_PEOPLE");
        assertThat(five.isChosen("VISITED_PEOPLE")).isFalse();
    }

    @Test
    void nothingChosenIsAMistake() throws IOException {
        assertThat(problemsWith("indicator-mapping.csv", "indicator,bucket,targetCode\n")).containsExactly("indicator-mapping.csv: no indicator is chosen");
    }

    @Test
    void aRowForTheBucketWinsOverTheStar() {
        Profile one = profile("one");
        assertThat(one.codes("VISITED_PEOPLE", "1")).extracting(Profile.Code::code).containsExactly("DataElem2c1");
        assertThat(one.codes("VISITED_PEOPLE", "2")).extracting(Profile.Code::code).containsExactly("DataElem002");
    }

    @Test
    void reportsEveryMistakeWithFileAndEntry() throws IOException {
        List<String> problems = problemsWith("indicators.yml", """
                indicators:
                  A: { source: nowhere }
                  B: { source: visits, filter: { typo: 1 } }
                  C: { source: visits, measure: { type: SUM } }
                """);
        assertThat(problems).containsExactly("indicators.yml: C: COUNT takes no field; SUM, DISTINCT and MERGE need one");

        problems = problemsWith("indicators.yml", """
                indicators:
                  A: { source: nowhere }
                  B: { source: visits, filter: { typo: 1 } }
                """);
        assertThat(problems).containsExactly("indicators.yml: A: unknown source 'nowhere'", "indicators.yml: B: unknown field 'typo'");
    }

    @Test
    void reportsTyposAndUnsafeSettings() throws IOException {
        assertThat(problemsWith("validation-rules.yml", "rules: { R: { type: AT_MOST, left: [GONE_*], right: [VISITS], severity: WARN } }"))
                .containsExactly("validation-rules.yml: R: no indicator matches 'GONE_*'");
        assertThat(problemsWith("validation-rules.yml", "rules: { R: { tpye: AT_MOST } }")).singleElement().asString()
                .contains("validation-rules.yml", "tpye");
        assertThat(problemsWith("boundary-mapping.csv", "boundaryCode,targetCode\nT1,Same\nT2,Same\n")).singleElement().asString()
                .contains("boundary-mapping.csv", "two boundaries");
        String profile = Files.readString(CONFIG.resolve("campaigns/one/profile.yml"));
        assertThat(problemsWith("profile.yml", profile.replace("campaignNumber: C1", ""))).singleElement().asString().contains("campaignNumber is missing");
        assertThat(problemsWith("profile.yml", profile.replace("type: DHIS2", "type: OTHER"))).singleElement().asString().contains("must be one of [DHIS2, REST]");
        assertThat(problemsWith("profile.yml", profile.replace("pack: visits", "pack: ../.."))).singleElement().asString().contains("there is no pack");
    }

    @Test
    void reportsMistakesInTheRestFormat() throws IOException {
        String profile = Files.readString(CONFIG.resolve("campaigns/three/profile.yml")).replace(", region: \"{boundary.region}\"", "")
                .replace("${TEST_REST_URL}", "http://rest");
        assertThat(problemsWith("profile.yml", profile.replace("{campaign}", "{campagne}"))).singleElement().asString()
                .contains("target REST", "item: unknown placeholder {campagne}");
        assertThat(problemsWith("profile.yml", profile.replace("{campaign}", "{boundary.region}"))).singleElement().asString().contains("{boundary.region} has no column in boundary-mapping.csv");
        assertThat(problemsWith("profile.yml", profile.replace("{items}", "list"))).singleElement().asString().contains("body needs either {items} or {item}");
        assertThat(problemsWith("profile.yml", profile.replace("undo:", "udno:"))).singleElement().asString().contains("udno");
        assertThat(problemsWith("profile.yml", profile.replace("send: { method: PUT, path: /reports }", "send: { path: /reports }")))
                .singleElement().asString().contains("need path and method");
    }

    @Test
    void anEmptyEntryIsAMistakeAndNotACrash() throws IOException {
        assertThat(problemsWith("validation-rules.yml", "rules: { R: { type: AT_MOST, left: [null], right: [VISITS], severity: WARN } }"))
                .anyMatch(p -> p.contains("is an entry empty"));
    }

    @Test
    void theCampaignTableMustBeComplete() throws IOException {
        Path file = Files.writeString(temp.resolve("campaign-table.yml"), "table: t\nlatestOnly: false\ndates: DATE\n");
        assertThatThrownBy(() -> ProfileLoader.campaignTable(file)).hasMessageContaining("campaign-table.yml").hasMessageContaining("are needed");
    }

    @Test
    void reportsAMistypedComboColumn() throws IOException {
        assertThat(problemsWith("indicator-mapping.csv", "indicator,bucket,targetCode,categoryOptionCmbo\nVISITS,*,X,Y\n")).singleElement().asString()
                .contains("unknown column 'categoryOptionCmbo'");
        String profile = Files.readString(CONFIG.resolve("campaigns/one/profile.yml"));
        assertThat(problemsWith("profile.yml", profile.replace("chunkSize: 5", "options: { attributeOptionCmbo: X }"))).singleElement().asString()
                .contains("can only have attributeOptionCombo");
    }

    @Test
    void reportsACsvRowThatWouldShift() throws IOException {
        assertThat(problemsWith("boundary-mapping.csv", "boundaryCode,targetCode\nT1,North, Upper\n")).anyMatch(p -> p.contains("more cells than columns"));
        assertThat(problemsWith("boundary-mapping.csv", "boundaryCode,targetCode\nT1,\"North\n")).anyMatch(p -> p.contains("not closed"));
    }

    private List<String> problemsWith(String file, String content) throws IOException {
        Path folder = temp.resolve("one");
        FileSystemUtils.deleteRecursively(folder);
        FileSystemUtils.copyRecursively(CONFIG.resolve("campaigns/one"), folder);
        Files.writeString(folder.resolve(file), content);
        ProfileLoader.Result result = ProfileLoader.load("x", CONFIG.toAbsolutePath().resolve("packs"), folder, s -> s, TARGETS);
        assertThat(result.profile()).isNull();
        return result.problems();
    }
}
