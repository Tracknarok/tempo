package com.cappielloantonio.tempo.subsonic.utils;

import java.io.IOException;
import java.util.concurrent.TimeUnit;
import okhttp3.Cache;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class CacheUtilTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void localServerAndOfflineCache() throws Exception {
        MockWebServer server = new MockWebServer();
        server.start();
        String base = server.url("/rest/").toString();
        try (Cache cache = new Cache(temp.newFolder(), 1024 * 1024)) {
            OkHttpClient client = new OkHttpClient.Builder()
                    .cache(cache)
                    .connectTimeout(2, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false)
                    .addInterceptor(new CacheUtil(60, 3600).offlineInterceptor)
                    .build();
            try {
                server.enqueue(cacheableResponse());
                server.enqueue(cacheableResponse());
                assertNetworkResponse(client, base + "getAlbum");
                assertNetworkResponse(client, base + "star");
            } finally {
                server.shutdown();
                client.connectionPool().evictAll();
            }

            try (Response response = client.newCall(request(base + "getAlbum")).execute()) {
                assertEquals(200, response.code());
                assertNotNull(response.cacheResponse());
                assertNull(response.networkResponse());
                assertEquals("local response", response.body().string());
            }
            // An uncached read must report the original connection error, not HTTP 504.
            assertConnectionFailure(client, base + "getArtist");
            // A previously cached write must not be reported as a successful write.
            assertConnectionFailure(client, base + "star");
            client.dispatcher().executorService().shutdown();
        }
    }

    private static MockResponse cacheableResponse() {
        return new MockResponse().setHeader("Cache-Control", "max-age=0")
                .setBody("local response");
    }

    private static Request request(String url) {
        return new Request.Builder().url(url).build();
    }

    private static void assertNetworkResponse(OkHttpClient client, String url) throws IOException {
        try (Response response = client.newCall(request(url)).execute()) {
            assertEquals(200, response.code());
            assertNotNull(response.networkResponse());
            assertEquals("local response", response.body().string());
        }
    }

    private static void assertConnectionFailure(OkHttpClient client, String url) {
        try (Response response = client.newCall(request(url)).execute()) {
            fail("Expected connection failure, got HTTP " + response.code());
        } catch (IOException expected) {
            // No cached success or synthetic HTTP 504.
        }
    }
}
