package com.github.kyanbrix.api.listenbrainz;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * One entry of a user's top artists chart.
 *
 * @param mbid null for artists ListenBrainz hasn't matched to MusicBrainz
 */
public record TopArtist(String name, String mbid, long listenCount) {

    static TopArtist fromJson(JsonNode node) {
        return new TopArtist(
                ListenBrainzClient.text(node.path("artist_name")),
                ListenBrainzClient.text(node.path("artist_mbid")),
                node.path("listen_count").asLong(0));
    }
}
