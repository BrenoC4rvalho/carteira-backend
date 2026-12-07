package br.com.carteira.identity;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ProductionSettingsTest {

    @Test
    void requiresHttpsSecretsAndSecureCookies() {
        assertThatThrownBy(() -> ProductionSettings.validate("http://example.test",
                "issuer", "audience", "/run/secrets/jwt_private_key", true))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ProductionSettings.validate("https://example.test",
                "issuer", "audience", "", true))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ProductionSettings.validate("https://example.test",
                "issuer", "audience", "/run/secrets/jwt_private_key", false))
                .isInstanceOf(IllegalStateException.class);
        assertThatCode(() -> ProductionSettings.validate("https://example.test",
                "issuer", "audience", "/run/secrets/jwt_private_key", true))
                .doesNotThrowAnyException();
    }
}
