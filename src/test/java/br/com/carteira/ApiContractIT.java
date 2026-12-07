package br.com.carteira;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest
class ApiContractIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping routes;

    @Test
    void openApiIsValidAndCoversEveryApiRoute() {
        var options = new ParseOptions();
        options.setResolve(true);
        var result = new OpenAPIV3Parser().readLocation(
                Path.of("docs/api/openapi.yaml").toAbsolutePath().toString(), null, options);
        assertThat(result.getMessages()).isEmpty();
        assertThat(result.getOpenAPI()).isNotNull();
        assertThat(result.getOpenAPI().getOpenapi()).isEqualTo("3.1.0");

        Set<String> implemented = new HashSet<>();
        routes.getHandlerMethods().forEach((mapping, handler) ->
                mapping.getPatternValues().stream()
                        .filter(path -> path.startsWith("/api/v1"))
                        .forEach(path -> mapping.getMethodsCondition().getMethods()
                                .forEach(method -> implemented.add(method.name() + " " + path))));

        Set<String> documented = new HashSet<>();
        result.getOpenAPI().getPaths().forEach((path, item) ->
                item.readOperationsMap().forEach((method, operation) -> {
                    documented.add(method.name() + " " + path);
                    assertThat(operation.getOperationId()).isNotBlank();
                }));
        assertThat(documented).containsExactlyInAnyOrderElementsOf(implemented);
    }
}
