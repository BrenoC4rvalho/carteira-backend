import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Minimal healthcheck utility guaranteed to be present in the runtime image. */
public final class HealthProbe {

    private HealthProbe() {
    }

    public static void main(String[] args) throws Exception {
        String path = args.length == 0 ? "/actuator/health/readiness" : args[0];
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:8080" + path))
                .timeout(Duration.ofSeconds(3)).GET().build();
        var response = HttpClient.newHttpClient().send(request,
                HttpResponse.BodyHandlers.discarding());
        if (response.statusCode() != 200) {
            System.exit(1);
        }
    }
}
