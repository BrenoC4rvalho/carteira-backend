package br.com.carteira;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class VersionGuardTest {

    @Test
    void requiresMatchingStrongEtag() {
        assertThat(VersionGuard.etag(3)).isEqualTo("\"3\"");
        VersionGuard.check("\"3\"", 3);
        assertThatThrownBy(() -> VersionGuard.check("\"2\"", 3))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("VERSION_CONFLICT"));
        assertThatThrownBy(() -> VersionGuard.check(null, 3))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("INVALID_VERSION"));
    }
}
