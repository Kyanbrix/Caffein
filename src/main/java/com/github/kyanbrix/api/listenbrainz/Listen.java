package com.github.kyanbrix.api.listenbrainz;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * One listen, or the track playing now. The MusicBrainz fields are null when
 * ListenBrainz hasn't matched the listen to a recording (common for playing-now).
 *
 * @param listenedAt     epoch seconds, or null while it's playing now
 * @param durationMs     0 when unknown
 * @param coverArtUrl    a Cover Art Archive thumbnail, or null
 */
public record Listen(String trackName, String artistName, String releaseName, Long listenedAt, boolean playingNow,
                     String recordingMbid, long durationMs, String coverArtUrl) {

    static Listen fromJson(JsonNode listen, boolean playingNow) {
        JsonNode metadata = listen.path("track_metadata");
        JsonNode info = metadata.path("additional_info");
        JsonNode mapping = metadata.path("mbid_mapping");

        long durationMs = info.path("duration_ms").asLong(0);
        if (durationMs <= 0) {
            // Some clients send whole seconds instead
            durationMs = info.path("duration").asLong(0) * 1000;
        }

        String recordingMbid = ListenBrainzClient.text(mapping.path("recording_mbid"));
        if (recordingMbid == null) {
            recordingMbid = ListenBrainzClient.text(info.path("recording_mbid"));
        }

        JsonNode listenedAt = listen.path("listened_at");
        return new Listen(
                ListenBrainzClient.text(metadata.path("track_name")),
                ListenBrainzClient.text(metadata.path("artist_name")),
                ListenBrainzClient.text(metadata.path("release_name")),
                playingNow || !listenedAt.canConvertToLong() ? null : listenedAt.asLong(),
                playingNow,
                recordingMbid,
                durationMs,
                ListenBrainzClient.coverArtUrl(mapping));
    }
}
