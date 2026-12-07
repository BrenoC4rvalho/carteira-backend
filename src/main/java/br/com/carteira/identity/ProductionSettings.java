package br.com.carteira.identity;

import jakarta.annotation.PostConstruct;
import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@Profile("prod")
class ProductionSettings {

    private final String baseUrl;
    private final String issuer;
    private final String audience;
    private final String privateKeyFile;
    private final boolean secureCookies;

    ProductionSettings(@Value("${app.public-base-url:}") String baseUrl,
            @Value("${app.auth.issuer:}") String issuer,
            @Value("${app.auth.audience:}") String audience,
            @Value("${app.auth.private-key-file:}") String privateKeyFile,
            @Value("${app.auth.secure-cookies:false}") boolean secureCookies) {
        this.baseUrl = baseUrl;
        this.issuer = issuer;
        this.audience = audience;
        this.privateKeyFile = privateKeyFile;
        this.secureCookies = secureCookies;
    }

    @PostConstruct
    void check() {
        validate(baseUrl, issuer, audience, privateKeyFile, secureCookies);
    }

    static void validate(String baseUrl, String issuer, String audience,
            String privateKeyFile, boolean secureCookies) {
        URI uri;
        try {
            uri = URI.create(baseUrl);
        } catch (RuntimeException exception) {
            throw new IllegalStateException("APP_PUBLIC_BASE_URL must be HTTPS", exception);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null) {
            throw new IllegalStateException("APP_PUBLIC_BASE_URL must be HTTPS");
        }
        if (issuer.isBlank() || audience.isBlank() || privateKeyFile.isBlank()
                || !secureCookies) {
            throw new IllegalStateException("Production JWT and Secure cookie settings required");
        }
    }
}
