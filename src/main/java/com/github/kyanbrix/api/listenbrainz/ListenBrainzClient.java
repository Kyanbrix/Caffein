package com.github.kyanbrix.api.listenbrainz;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.concurrent.TimeUnit;

/**
 * The read-only ListenBrainz API calls the bot makes. Reads need no token.
 * Everything here blocks, so call it from an executor, never from the JDA event thread.
 */
public final class ListenBrainzClient {

    private static final String API_URL = "https://api.listenbrainz.org/1/";
    private static final String USER_AGENT = "CaffeinBot/1.0";

    /** The most entries one stats request returns; ListenBrainz caps larger counts to this. */
    public static final int MAX_STATS_COUNT = 1000;

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build();

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ListenBrainzClient() {}

    /** The track the user is playing right now, or null if nothing is. */
    public static Listen playingNow(String user) throws ListenBrainzException {
        JsonNode listens = get(userUrl(user, "playing-now").build()).path("payload").path("listens");
        return listens.isEmpty() ? null : Listen.fromJson(listens.get(0), true);
    }

    /** The user's most recent listen, or null if they have none. */
    public static Listen latestListen(String user) throws ListenBrainzException {
        HttpUrl url = userUrl(user, "listens").addQueryParameter("count", "1").build();
        JsonNode listens = get(url).path("payload").path("listens");
        return listens.isEmpty() ? null : Listen.fromJson(listens.get(0), false);
    }

    public static long listenCount(String user) throws ListenBrainzException {
        return get(userUrl(user, "listen-count").build()).path("payload").path("count").asLong(0);
    }

    public static StatsPage<TopRecording> topRecordings(String user, ListenBrainzRange range, int offset, int count) throws ListenBrainzException {
        return stats(user, "recordings", "recordings", "total_recording_count", range, offset, count, TopRecording::fromJson);
    }

    public static StatsPage<TopArtist> topArtists(String user, ListenBrainzRange range, int offset, int count) throws ListenBrainzException {
        return stats(user, "artists", "artists", "total_artist_count", range, offset, count, TopArtist::fromJson);
    }

    /**
     * The username as ListenBrainz writes it, or null if no such user exists.
     * Lookups ignore case, so "ROB" finds "rob"; the search gives back the real casing.
     */
    public static String findUser(String name) throws ListenBrainzException {
        try {
            listenCount(name);
        } catch (ListenBrainzException e) {
            if (e.getCode() == ListenBrainzException.NOT_FOUND) return null;
            throw e;
        }

        try {
            HttpUrl url = HttpUrl.get(API_URL).newBuilder()
                    .addPathSegments("search/users/")
                    .addQueryParameter("search_term", name)
                    .build();
            for (JsonNode user : get(url).path("users")) {
                String found = text(user.path("user_name"));
                if (found != null && found.equalsIgnoreCase(name)) {
                    return found;
                }
            }
        } catch (ListenBrainzException ignored) {
            // The user exists either way; keep their own spelling
        }
        return name;
    }

    public static String profileUrl(String user) {
        return HttpUrl.get("https://listenbrainz.org/").newBuilder()
                .addPathSegment("user")
                .addPathSegment(user)
                .addPathSegment("")
                .build()
                .toString();
    }

    /** The MusicBrainz page of a recording, or null without an ID; ListenBrainz has no track pages. */
    public static String recordingUrl(String recordingMbid) {
        return recordingMbid == null ? null : "https://musicbrainz.org/recording/" + recordingMbid;
    }

    // ---- shared with the response records ----

    /** A non-blank string field, or null. */
    static String text(JsonNode node) {
        if (node == null || !node.isTextual()) return null;
        String value = node.asText();
        return value.isBlank() ? null : value;
    }

    /**
     * A 500px Cover Art Archive thumbnail from an object with {@code caa_release_mbid}
     * and {@code caa_id}, or null if either is missing. The URL redirects to archive.org.
     */
    static String coverArtUrl(JsonNode node) {
        String release = text(node.path("caa_release_mbid"));
        JsonNode id = node.path("caa_id");
        if (release == null || !id.canConvertToLong()) return null;
        return "https://coverartarchive.org/release/" + release + "/" + id.asLong() + "-500.jpg";
    }

    // ---- requests ----

    private static <T> StatsPage<T> stats(String user, String path, String listField, String totalField,
                                          ListenBrainzRange range, int offset, int count,
                                          Function<JsonNode, T> parser) throws ListenBrainzException {
        HttpUrl url = HttpUrl.get(API_URL).newBuilder()
                .addPathSegment("stats")
                .addPathSegment("user")
                .addPathSegment(user)
                .addPathSegment(path)
                .addQueryParameter("range", range.code())
                .addQueryParameter("offset", String.valueOf(offset))
                .addQueryParameter("count", String.valueOf(Math.min(count, MAX_STATS_COUNT)))
                .build();

        JsonNode root = fetch(url);
        if (root == null) {
            return StatsPage.notCalculated();
        }

        JsonNode payload = root.path("payload");
        List<T> items = new ArrayList<>();
        for (JsonNode node : payload.path(listField)) {
            items.add(parser.apply(node));
        }
        return new StatsPage<>(true, List.copyOf(items), payload.path(totalField).asLong(items.size()),
                payload.path("last_updated").asLong(0));
    }

    private static HttpUrl.Builder userUrl(String user, String endpoint) {
        return HttpUrl.get(API_URL).newBuilder()
                .addPathSegment("user")
                .addPathSegment(user)
                .addPathSegment(endpoint);
    }

    /** The parsed body of an endpoint that always has one. */
    private static JsonNode get(HttpUrl url) throws ListenBrainzException {
        JsonNode root = fetch(url);
        if (root == null) {
            throw new ListenBrainzException(ListenBrainzException.UNKNOWN, "HTTP 204 from " + url.encodedPath());
        }
        return root;
    }

    /** The parsed body, or null for 204 No Content (stats ListenBrainz hasn't worked out). */
    private static JsonNode fetch(HttpUrl url) throws ListenBrainzException {
        Request request = new Request.Builder().url(url).header("User-Agent", USER_AGENT).get().build();

        try (Response response = HTTP.newCall(request).execute()) {
            if (response.code() == 204) {
                return null;
            }

            ResponseBody body = response.body();
            String text = body == null ? "" : body.string();

            JsonNode root;
            try {
                root = MAPPER.readTree(text);
            } catch (IOException e) {
                throw new ListenBrainzException(response.isSuccessful() ? ListenBrainzException.UNKNOWN : response.code(),
                        "HTTP " + response.code() + " with a non-JSON body");
            }

            // Errors look like {"code": 404, "error": "Cannot find user: x"}
            if (!response.isSuccessful()) {
                String message = root == null ? null : text(root.path("error"));
                throw new ListenBrainzException(response.code(), message != null ? message : "HTTP " + response.code());
            }
            if (root == null || root.isMissingNode()) {
                throw new ListenBrainzException(ListenBrainzException.UNKNOWN, "HTTP " + response.code() + " with an empty body");
            }
            return root;
        } catch (IOException e) {
            throw new ListenBrainzException("Request to ListenBrainz failed", e);
        }
    }
}
