package dev.studyforge.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class IndexBackoffTest {
    @Test
    void delayIsBoundedEvenAfterLongOutage() {
        assertThat(IndexSync.backoff(0)).isEqualTo(6);
        assertThat(IndexSync.backoff(1)).isEqualTo(12);
        assertThat(IndexSync.backoff(4)).isEqualTo(96);
        assertThat(IndexSync.backoff(1000)).isEqualTo(900);
    }
}
