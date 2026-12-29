package org.egov.campaignconnector;

import org.egov.campaignconnector.config.ConfigException;
import org.egov.campaignconnector.query.FilterCompiler;
import org.egov.campaignconnector.query.SqlParams;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FilterCompilerTest {

    private final SqlParams params = new SqlParams();
    private final FilterCompiler filters = new FilterCompiler(Map.of("status", "st", "age", "a", "bad", "a); DROP TABLE x"),
            Map.of("ok", Map.of("status", "OK"), "loop", List.of("loop")), params);

    @Test
    void valuesNeverEnterTheSql() {
        assertThat(filters.compile(Map.of("status", "x' OR 1=1"))).isEqualTo("(st = {p0:String})");
        assertThat(params.values()).containsEntry("p0", "x' OR 1=1");
    }

    @Test
    void combinesConditions() {
        assertThat(filters.compile(List.of("ok", Map.of("age", Map.of("gte", 3))))).isEqualTo("((st = {p0:String}) AND (a >= {p1:Int64}))");
        assertThat(filters.compile(Map.of("anyOf", List.of("ok", Map.of("not", Map.of("age", List.of(1, 2)))))))
                .isEqualTo("(((st = {p2:String}) OR (NOT ((a IN ({p3:Int64}, {p4:Int64}))))))");
        assertThat(filters.compile(null)).isEqualTo("1");
    }

    @Test
    void refusesMistakes() {
        assertThatThrownBy(() -> filters.compile(Map.of("stauts", "OK"))).isInstanceOf(ConfigException.class).hasMessageContaining("stauts");
        assertThatThrownBy(() -> filters.compile("nope")).hasMessageContaining("unknown fragment");
        assertThatThrownBy(() -> filters.compile("loop")).hasMessageContaining("refers to itself");
        assertThatThrownBy(() -> filters.compile(Map.of("bad", 1))).hasMessageContaining("not a plain table or column name");
        assertThatThrownBy(() -> filters.compile(Map.of("age", List.of()))).hasMessageContaining("empty");
        assertThatThrownBy(() -> filters.compile(Map.of("age", Map.of("over", 3)))).hasMessageContaining("over");
    }
}
