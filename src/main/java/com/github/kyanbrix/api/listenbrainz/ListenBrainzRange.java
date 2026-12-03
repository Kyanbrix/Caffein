package com.github.kyanbrix.api.listenbrainz;

/**
 * The time ranges ListenBrainz's user stats accept. ListenBrainz has no rolling
 * ranges: "week", "month" and "year" are the previous calendar ones, and the
 * "this_" ranges run from the start of the current one.
 */
public enum ListenBrainzRange {

    THIS_WEEK("this_week", "This week", "Since Monday"),
    THIS_MONTH("this_month", "This month", "Since the 1st of the month"),
    THIS_YEAR("this_year", "This year", "Since January 1"),
    LAST_WEEK("week", "Last week", "The previous Monday to Sunday"),
    LAST_MONTH("month", "Last month", "The previous calendar month"),
    LAST_YEAR("year", "Last year", "The previous calendar year"),
    ALL_TIME("all_time", "All time", "Every listen");

    private final String code;
    private final String label;
    private final String description;

    ListenBrainzRange(String code, String label, String description) {
        this.code = code;
        this.label = label;
        this.description = description;
    }

    /** The value ListenBrainz's API takes, also used in button and menu IDs. */
    public String code() { return code; }
    public String label() { return label; }
    public String description() { return description; }

    /** The range for an API code, or null if it isn't one (old Last.fm buttons carry codes like "1month"). */
    public static ListenBrainzRange fromCode(String code) {
        for (ListenBrainzRange range : values()) {
            if (range.code.equals(code)) return range;
        }
        return null;
    }
}
