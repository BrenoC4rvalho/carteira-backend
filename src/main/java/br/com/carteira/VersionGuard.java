package br.com.carteira;

import org.springframework.http.HttpStatus;

public final class VersionGuard {

    private VersionGuard() {
    }

    public static String etag(long version) {
        return "\"" + version + "\"";
    }

    public static void check(String ifMatch, long currentVersion) {
        if (ifMatch == null || !ifMatch.matches("\"[0-9]+\"")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_VERSION",
                    "A strong numeric If-Match value is required");
        }
        if (!etag(currentVersion).equals(ifMatch)) {
            throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT",
                    "The resource version has changed");
        }
    }
}
