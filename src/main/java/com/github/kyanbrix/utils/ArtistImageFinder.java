package com.github.kyanbrix.utils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import se.michaelthelin.spotify.SpotifyApi;
import se.michaelthelin.spotify.exceptions.detailed.ForbiddenException;
import se.michaelthelin.spotify.exceptions.detailed.TooManyRequestsException;
import se.michaelthelin.spotify.model_objects.specification.Artist;
import se.michaelthelin.spotify.model_objects.specification.Image;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


public final class ArtistImageFinder {

    private static final Logger log = LoggerFactory.getLogger(ArtistImageFinder.class);

    private static final String USER_AGENT = "CaffeinBot/1.0 (https://github.com/Kyanbrix/Caffein)";
    private static final String WIKIDATA_API = "https://www.wikidata.org/w/api.php";
    private static final int PHOTO_WIDTH = 500;

    private static final Pattern MBID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern QID = Pattern.compile("Q\\d+");
    private static final Pattern SPOTIFY_ID = Pattern.compile("[0-9A-Za-z]{22}");
    private static final Pattern NEXT_DATA = Pattern.compile("<script id=\"__NEXT_DATA__\" type=\"application/json\">(.*?)</script>", Pattern.DOTALL);
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern TITLE_EXTRAS = Pattern.compile("\\s*[(\\[].*?[)\\]]|\\s+-\\s+.*$|\\s+(feat\\.?|ft\\.?|featuring)\\s+.*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NOT_LETTER_OR_DIGIT = Pattern.compile("[^\\p{L}\\p{N}]+");

    private static final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build();
    private static final ObjectMapper mapper = new ObjectMapper();

    public record ResolvedArtist(String name, String photoUrl) {}

    private enum Source { SPOTIFY, WIKIDATA, NONE }

    private record Found(ResolvedArtist artist, Source source) {}


    private static final Cache<String, Found> CACHE = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfter(new Expiry<String, Found>() {
                @Override
                public long expireAfterCreate(String key, Found found, long currentTime) {
                    Duration lifetime = found.source() == Source.SPOTIFY ? Duration.ofDays(5) : Duration.ofHours(6);
                    return lifetime.toNanos();
                }

                @Override
                public long expireAfterUpdate(String key, Found found, long currentTime, long currentDuration) {
                    return expireAfterCreate(key, found, currentTime);
                }

                @Override
                public long expireAfterRead(String key, Found found, long currentTime, long currentDuration) {
                    return currentDuration;
                }
            })
            .build();

    private ArtistImageFinder() {}

    public static ResolvedArtist resolve(String chartName, String mbid, String userSong) {
        String validMbid = mbid != null && MBID.matcher(mbid).matches() ? mbid : null;
        // Case-sensitive on purpose: differently cased names can be different artists
        String key = chartName + "\u0000" + Objects.toString(validMbid, "") + "\u0000" + Objects.toString(userSong, "");

        Found cached = CACHE.getIfPresent(key);
        if (cached != null) {
            return cached.artist();
        }

        Found found = lookUp(chartName, validMbid, userSong);
        log.debug("Artist '{}' (mbid {}, song '{}') resolved to '{}' from {}: {}",
                chartName, mbid, userSong, found.artist().name(), found.source(), found.artist().photoUrl());
        CACHE.put(key, found);
        return found.artist();
    }

    public static BufferedImage download(String url) {
        Request request = new Request.Builder().url(url).header("User-Agent", USER_AGENT).build();
        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                log.warn("Image {} returned HTTP {}", url, response.code());
                return null;
            }
            // In memory: ImageIO.read(InputStream) would buffer through a temp file on disk
            return ImageIO.read(new MemoryCacheImageInputStream(new ByteArrayInputStream(response.body().bytes())));
        } catch (Exception e) {
            log.warn("Failed to download image {}: {}", url, e.getMessage());
            return null;
        }
    }

    private record Identity(String mbid, String creditedName, String spotifyId, EmbedArtist spotify, String wikidataPhoto) {}

    private static Found lookUp(String chartName, String mbid, String userSong) {
        Identity identity = mbid == null ? null : identify(mbid, null);

        // Check the chart's pick against the song the user actually plays
        if (userSong != null && (identity == null || identity.spotify() == null || !identity.spotify().hasSong(userSong))) {
            MusicBrainzClient.CreditedArtist credited = MusicBrainzClient.creditedArtist(baseTitle(userSong), chartName);
            if (credited != null) {
                if (identity == null || !credited.mbid().equals(identity.mbid())) {
                    log.debug("'{}' by '{}' is credited to {} ({}), not the chart's {}",
                            userSong, chartName, credited.name(), credited.mbid(), mbid);
                    identity = identify(credited.mbid(), credited.name());
                } else if (identity.creditedName() == null) {
                    identity = new Identity(identity.mbid(), credited.name(), identity.spotifyId(), identity.spotify(), identity.wikidataPhoto());
                }
            }
        }

        if (identity != null) {
            String name = identity.spotify() != null ? identity.spotify().name()
                    : identity.creditedName() != null ? identity.creditedName() : chartName;
            if (identity.spotify() != null && identity.spotify().photoUrl() != null) {
                return new Found(new ResolvedArtist(name, identity.spotify().photoUrl()), Source.SPOTIFY);
            }
            if (identity.wikidataPhoto() != null) {
                return new Found(new ResolvedArtist(name, commonsUrl(identity.wikidataPhoto())), Source.WIKIDATA);
            }
            // A known artist without a photo anywhere: a name search could only find someone else
            if (identity.spotifyId() != null) {
                return new Found(new ResolvedArtist(name, null), Source.NONE);
            }
        }

        // No ID to go by: an exact-name Spotify search is all that's left
        String photo = spotifyByName(chartName);
        return new Found(new ResolvedArtist(chartName, photo), photo != null ? Source.SPOTIFY : Source.NONE);
    }

    private static Identity identify(String mbid, String creditedName) {
        WikidataArtist wikidata = wikidata(mbid);
        String spotifyId = wikidata != null ? wikidata.spotifyId() : null;
        if (spotifyId == null) {
            // Smaller artists often have no Wikidata entry, but MusicBrainz links their Spotify page
            spotifyId = MusicBrainzClient.spotifyId(mbid);
        }
        EmbedArtist spotify = spotifyId == null ? null : spotifyArtist(spotifyId);
        return new Identity(mbid, creditedName, spotifyId, spotify, wikidata != null ? wikidata.photoFile() : null);
    }

    static String baseTitle(String title) {
        String base = TITLE_EXTRAS.matcher(Normalizer.normalize(title, Normalizer.Form.NFC)).replaceAll("");
        base = NOT_LETTER_OR_DIGIT.matcher(base.toLowerCase(Locale.ROOT)).replaceAll(" ").trim();
        // A title that's all extras, like "(Intro)", keeps its full text instead of vanishing
        return base.isEmpty() ? NOT_LETTER_OR_DIGIT.matcher(title.toLowerCase(Locale.ROOT)).replaceAll(" ").trim() : base;
    }



    record EmbedArtist(String name, String photoUrl, List<String> songs) {
        boolean hasSong(String title) {
            String wanted = baseTitle(title);
            return songs.stream().anyMatch(song -> baseTitle(song).equals(wanted));
        }
    }


    private static EmbedArtist spotifyArtist(String spotifyId) {
        HttpUrl url = HttpUrl.get("https://open.spotify.com/embed/artist/" + spotifyId);
        Request request = new Request.Builder().url(url).header("User-Agent", USER_AGENT).build();

        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                log.warn("Spotify embed page for artist {} returned HTTP {}", spotifyId, response.code());
                return null;
            }

            EmbedArtist artist = parseEmbed(spotifyId, response.body().string());
            if (artist == null) {
                log.warn("Spotify embed page for artist {} had no artist data; its layout may have changed", spotifyId);
            }
            return artist;
        } catch (Exception e) {
            log.warn("Spotify embed lookup for artist {} failed: {}", spotifyId, e.getMessage());
            return null;
        }
    }

    static EmbedArtist parseEmbed(String spotifyId, String html) throws IOException {
        Matcher data = NEXT_DATA.matcher(html);
        if (!data.find()) {
            return null;
        }

        JsonNode entity = mapper.readTree(data.group(1)).path("props").path("pageProps").path("state").path("data").path("entity");
        String name = entity.path("name").asText("");
        if (!spotifyId.equals(entity.path("id").asText()) || name.isEmpty()) {
            return null;
        }

        String largest = null;
        long largestArea = 0;
        for (JsonNode image : entity.path("visualIdentity").path("image")) {
            long area = image.path("maxWidth").asLong() * image.path("maxHeight").asLong();
            String imageUrl = image.path("url").asText("");
            if (!imageUrl.isEmpty() && area > largestArea) {
                largest = imageUrl;
                largestArea = area;
            }
        }

        List<String> songs = new ArrayList<>();
        for (JsonNode track : entity.path("trackList")) {
            String title = track.path("title").asText("");
            if (!title.isEmpty()) songs.add(title);
        }
        return new EmbedArtist(name, largest, songs);
    }

    private static String spotifyByName(String name) {
        String accessToken = SpotifyAccessToken.get();
        if (accessToken == null) return null;

        try {
            Artist[] results = new SpotifyApi.Builder().setAccessToken(accessToken).build()
                    .searchArtists(name).limit(10).build().execute().getItems();

            List<Candidate> candidates = Arrays.stream(results)
                    .map(result -> new Candidate(result.getName(),
                            result.getPopularity() == null ? 0 : result.getPopularity(),
                            result.getFollowers() == null || result.getFollowers().getTotal() == null ? 0 : result.getFollowers().getTotal(),
                            largestImage(result.getImages())))
                    .toList();
            return pickByName(name, candidates);
        } catch (ForbiddenException | TooManyRequestsException e) {
            SpotifyAccessToken.backOff(e.getMessage());
        } catch (Exception e) {
            log.warn("Spotify artist search for '{}' failed: {}", name, e.getMessage());
        }
        return null;
    }

    record Candidate(String name, int popularity, int followers, String imageUrl) {}

    static String pickByName(String name, List<Candidate> candidates) {
        String wanted = normalize(name);
        if (wanted.isEmpty()) return null;

        return candidates.stream()
                .filter(candidate -> candidate.imageUrl() != null && normalize(candidate.name()).equals(wanted))
                .max(Comparator.comparingInt(Candidate::popularity).thenComparingInt(Candidate::followers))
                .map(Candidate::imageUrl)
                .orElse(null);
    }


    static String normalize(String name) {
        return WHITESPACE.matcher(Normalizer.normalize(name, Normalizer.Form.NFC)).replaceAll(" ").trim();
    }

    /** Spotify lists images largest first. */
    private static String largestImage(Image[] images) {
        if (images == null) return null;
        for (Image image : images) {
            if (image.getUrl() != null && !image.getUrl().isEmpty()) {
                return image.getUrl();
            }
        }
        return null;
    }

    // ---- Wikidata ----

    private record WikidataArtist(String spotifyId, String photoFile) {}

    private static WikidataArtist wikidata(String mbid) {
        try {
            JsonNode search = getJson(HttpUrl.get(WIKIDATA_API).newBuilder()
                    .addQueryParameter("action", "query")
                    .addQueryParameter("list", "search")
                    .addQueryParameter("srsearch", "haswbstatement:P434=" + mbid)
                    .addQueryParameter("srlimit", "1")
                    .addQueryParameter("format", "json")
                    .build());
            JsonNode hit = search.path("query").path("search").path(0);
            String qid = hit.path("title").asText("");
            if (!QID.matcher(qid).matches()) {
                return null;
            }

            JsonNode claims = getJson(HttpUrl.get(WIKIDATA_API).newBuilder()
                    .addQueryParameter("action", "wbgetentities")
                    .addQueryParameter("ids", qid)
                    .addQueryParameter("props", "claims")
                    .addQueryParameter("format", "json")
                    .build()).path("entities").path(qid).path("claims");

            String spotifyId = bestClaim(claims.path("P1902"));
            if (spotifyId != null && !SPOTIFY_ID.matcher(spotifyId).matches()) {
                spotifyId = null;
            }
            return new WikidataArtist(spotifyId, bestClaim(claims.path("P18")));
        } catch (Exception e) {
            log.warn("Wikidata lookup for MusicBrainz artist {} failed: {}", mbid, e.getMessage());
            return null;
        }
    }

    private static String bestClaim(JsonNode claims) {
        String normal = null;
        for (JsonNode claim : claims) {
            String rank = claim.path("rank").asText();
            String value = claim.path("mainsnak").path("datavalue").path("value").asText(null);
            if (value == null || value.isBlank() || "deprecated".equals(rank)) continue;
            if ("preferred".equals(rank)) return value;
            if (normal == null) normal = value;
        }
        return normal;
    }

    private static String commonsUrl(String file) {
        return HttpUrl.get("https://commons.wikimedia.org/wiki/Special:FilePath/").newBuilder()
                .addPathSegment(file.replace(' ', '_'))
                .addQueryParameter("width", String.valueOf(PHOTO_WIDTH))
                .build()
                .toString();
    }

    private static JsonNode getJson(HttpUrl url) throws IOException {
        Request request = new Request.Builder().url(url).header("User-Agent", USER_AGENT).build();
        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                throw new IOException("HTTP " + response.code());
            }
            return Objects.requireNonNull(mapper.readTree(response.body().string()));
        }
    }
}
