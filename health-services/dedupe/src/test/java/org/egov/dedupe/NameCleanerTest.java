package org.egov.dedupe;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class NameCleanerTest {
    @Test
    void cleansSpellingDifferences() {
        assertThat(NameCleaner.clean("  Zé-Marie   O'Neil ")).isEqualTo("ze marie oneil");
        assertThat(NameCleaner.key("Hassann ɗan")).isEqualTo(NameCleaner.key("hasan DAN"));
        assertThat(NameCleaner.key(" ... ")).isEmpty();
    }
}
