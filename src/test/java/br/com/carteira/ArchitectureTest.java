package br.com.carteira;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ArchitectureTest {

    @Test
    void modulesRespectTheirDeclaredDependencies() {
        var modules = ApplicationModules.of(CarteiraApplication.class);

        assertThat(modules.stream().map(module -> module.getIdentifier().toString()))
                .containsExactlyInAnyOrder("identity", "wallets", "budget", "accounts",
                        "schedule", "transactions", "cards", "overview");
        modules.verify();
    }
}
