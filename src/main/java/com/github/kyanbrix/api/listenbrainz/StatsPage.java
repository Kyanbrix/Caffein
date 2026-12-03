package com.github.kyanbrix.api.listenbrainz;

import java.util.List;

/**
 * One page of a user's stats chart. ListenBrainz works stats out in batches
 * (about daily), not live, and answers "no content" for a range it hasn't
 * worked out yet or that has no listens; that's a page with {@code calculated} false.
 *
 * @param total       how many entries the whole chart has
 * @param lastUpdated epoch seconds when ListenBrainz last worked the chart out, or 0
 */
public record StatsPage<T>(boolean calculated, List<T> items, long total, long lastUpdated) {

    static <T> StatsPage<T> notCalculated() {
        return new StatsPage<>(false, List.of(), 0, 0);
    }
}
