package dev.cgt.pixelplace.pixel.web;

import dev.cgt.pixelplace.auth.jwt.ServiceJwtTokens;
import dev.cgt.pixelplace.auth.oauth2.LoginTestSupport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.*;

/** 전용 3307 스키마·Redis DB 1·별도 WAL·LoginTestSupport 키로 기동한 loopback 서버 대상. */
@Tag("mysql-integration")
@EnabledIfEnvironmentVariable(named = "PIXEL_PLACE_COOLDOWN_HTTP_TEST", matches = "true")
class PixelCooldownHttpIntegrationTest {
    private static final URI SERVER = URI.create("http://127.0.0.1:18307");
    private static final int X = 1;
    private static final int Y = 2;

    @Test
    void sameUserSecondColorIsRejectedAndTileKeepsFirstColor() throws Exception {
        var tokens = new ServiceJwtTokens(LoginTestSupport.PROPERTIES, Clock.systemUTC());
        String access = tokens.issueAccess(9_015_000_001L).getTokenValue();
        var json = new ObjectMapper();
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            long start = System.nanoTime();
            var first = place(client, access, 3);
            assertEquals(200, first.statusCode());
            assertTrue(json.readTree(first.body()).path("accepted").asBoolean());

            var second = place(client, access, 4);
            long elapsed = Duration.ofNanos(System.nanoTime() - start).toMillis();
            assertEquals(429, second.statusCode());
            long remaining = json.readTree(second.body()).path("remainingMillis").asLong();
            assertTrue(elapsed < 180_000 && remaining >= 180_000 - elapsed && remaining <= 180_000);

            var get = HttpRequest.newBuilder(SERVER.resolve("/api/tiles/0/0/0"))
                    .timeout(Duration.ofSeconds(10)).GET().build();
            var tile = client.send(get, HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, tile.statusCode());
            try (var gzip = new GZIPInputStream(new ByteArrayInputStream(tile.body()))) {
                byte[] pixels = gzip.readAllBytes();
                assertEquals(256 * 256, pixels.length);
                int color = Byte.toUnsignedInt(pixels[Y * 256 + X]);
                assertEquals(3, color);
                System.out.printf("COOLDOWN_HTTP first=%d second=%d elapsedMs=%d remainingMs=%d tile=%d color=%d%n",
                        first.statusCode(), second.statusCode(), elapsed, remaining, tile.statusCode(), color);
            }
        }
    }

    private HttpResponse<String> place(HttpClient client, String access, int color) throws Exception {
        String body = "{\"x\":%d,\"y\":%d,\"color\":%d}".formatted(X, Y, color);
        var post = HttpRequest.newBuilder(SERVER.resolve("/api/pixels"))
                .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + access)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return client.send(post, HttpResponse.BodyHandlers.ofString());
    }
}
