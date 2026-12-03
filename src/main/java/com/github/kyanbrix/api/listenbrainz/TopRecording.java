package com.github.kyanbrix.api.listenbrainz;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

/**
 * One entry of a user's top recordings chart.
 *
 * @param artistName    the whole credit, e.g. "A feat. B"
 * @param creditedNames each credited artist's name on its own; empty when ListenBrainz has no mapping
 * @param recordingMbid null when the listens aren't matched to a MusicBrainz recording
 * @param coverArtUrl   a Cover Art Archive thumbnail, or null
 */
public record TopRecording(String trackName, String artistName, List<String> creditedNames, String releaseName,
                           long listenCount, String recordingMbid, String coverArtUrl) {

    static TopRecording fromJson(JsonNode node) {
        List<String> credited = new ArrayList<>();
        for (JsonNode artist : node.path("artists")) {
            String name = ListenBrainzClient.text(artist.path("artist_credit_name"));
            if (name != null) credited.add(name);
        }

        return new TopRecording(
                ListenBrainzClient.text(node.path("track_name")),
                ListenBrainzClient.text(node.path("artist_name")),
                List.copyOf(credited),
                ListenBrainzClient.text(node.path("release_name")),
                node.path("listen_count").asLong(0),
                ListenBrainzClient.text(node.path("recording_mbid")),
                ListenBrainzClient.coverArtUrl(node));
    }
}
