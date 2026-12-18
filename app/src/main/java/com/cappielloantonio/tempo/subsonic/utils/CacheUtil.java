package com.cappielloantonio.tempo.subsonic.utils;

import java.io.IOException;

import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.Response;

public class CacheUtil {
    private int maxAge;
    private int maxStale;

    public CacheUtil(int maxAge, int maxStale) {
        this.maxAge = maxAge;
        this.maxStale = maxStale;
    }

    public Interceptor onlineInterceptor = chain -> {
        Response response = chain.proceed(chain.request());
        return response.newBuilder()
                .header("Cache-Control", "public, max-age=" + maxAge)
                .removeHeader("Pragma")
                .build();
    };

    public Interceptor offlineInterceptor = chain -> {
        Request request = chain.request();
        String path = request.url().encodedPath();
        boolean lyrics = path.endsWith("/getLyrics") || path.endsWith("/getLyricsBySongId");
        // Fresh lyrics and never treat cached writes or ping as an acknowledgement.
        if (lyrics || !isReadRequest(request))
            request = request.newBuilder().header("Cache-Control", lyrics ? "no-cache" : "no-cache, no-store").build();
        try {
            // A local server can be reachable without Internet access.
            return chain.proceed(request);
        } catch (IOException failure) {
            if (chain.call().isCanceled() || !isReadRequest(request))
                throw failure;

            // Fall back to the cache after a connection failure.
            Request cached = request.newBuilder()
                    .header("Cache-Control", "only-if-cached, max-stale=" + maxStale)
                    .removeHeader("Pragma")
                    .build();

            Response response = chain.proceed(cached);
            if (response.code() != 504) return response;

            response.close();
            throw failure;
        }
    };

    private static boolean isReadRequest(Request request) {
        // Subsonic also uses GET for write operations.
        String path = request.url().encodedPath();
        String endpoint = path.substring(path.lastIndexOf('/') + 1);

        return request.method().equals("GET")
                && (endpoint.startsWith("get") || endpoint.startsWith("search"));
    }
}
