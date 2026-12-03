package com.github.kyanbrix.component.slashcommand;

import com.github.kyanbrix.api.listenbrainz.Listen;
import com.github.kyanbrix.api.listenbrainz.ListenBrainzClient;
import com.github.kyanbrix.api.listenbrainz.ListenBrainzRange;
import com.github.kyanbrix.api.listenbrainz.TopRecording;
import com.github.kyanbrix.component.slashcommand.data.TrackMetadata;
import com.github.kyanbrix.component.slashcommand.responses.LrcLibResponse;
import com.github.kyanbrix.utils.Constant;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.container.Container;
import net.dv8tion.jda.api.components.container.ContainerChildComponent;
import net.dv8tion.jda.api.components.mediagallery.MediaGallery;
import net.dv8tion.jda.api.components.mediagallery.MediaGalleryItem;
import net.dv8tion.jda.api.components.section.Section;
import net.dv8tion.jda.api.components.selections.SelectOption;
import net.dv8tion.jda.api.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.components.separator.Separator;
import net.dv8tion.jda.api.components.textdisplay.TextDisplay;
import net.dv8tion.jda.api.components.thumbnail.Thumbnail;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.utils.FileUpload;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;
import net.dv8tion.jda.api.utils.TimeFormat;

import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Builds the Components V2 messages for /fm; no network calls happen here. */
final class ListenBrainzViews {

    private static final String NOW_PLAYING_EMOJI = "<a:emojigg_cd:1548026549175853067>";
    private static final String STATS_EMOJI = "<:Stats:1545648322805637132>";
    private static final String[] MEDALS = {"🥇", "🥈", "🥉"};

    /** Track and artist names are cut to this; a few are absurdly long. */
    private static final int NAME_LIMIT = 100;
    /**
     * Every text in a components message shares a 4000 character budget. A lyrics
     * page plus its header and escaping stays well under it.
     */
    static final int LYRICS_PAGE_LIMIT = 1800;

    private ListenBrainzViews() {}

    // ---- now playing ----

    static Container nowPlaying(String username, Listen listen, TrackMetadata metadata, long totalListens) {
        StringBuilder text = new StringBuilder("-# ");
        if (listen.playingNow()) {
            text.append(NOW_PLAYING_EMOJI).append(" Now playing");
        } else {
            text.append("🕒 Last played");
            if (listen.listenedAt() != null) {
                text.append(' ').append(TimeFormat.RELATIVE.format(listen.listenedAt() * 1000));
            }
        }
        text.append(" · ").append(profileLink(username));

        text.append("\n## ").append(link(listen.trackName(), ListenBrainzClient.recordingUrl(listen.recordingMbid())));
        text.append("\n**").append(escape(listen.artistName())).append("**");
        if (listen.releaseName() != null) {
            text.append(" · *").append(escape(listen.releaseName())).append('*');
        }
        if (listen.durationMs() > 0) {
            text.append("\n-# ").append(formatDuration(listen.durationMs()));
        }

        List<ContainerChildComponent> components = new ArrayList<>();
        components.add(withArtwork(metadata.artworkUrl(), text.toString()));
        components.add(Separator.createDivider(Separator.Spacing.LARGE));
        components.add(TextDisplay.of("-# " + number(totalListens) + (totalListens == 1 ? " listen" : " listens") + " in total"));
        return Container.of(components).withAccentColor(metadata.accentColor());
    }

    // ---- top tracks ----

    /**
     * One page of top tracks with the range menu and pager.
     *
     * @param artwork     the metadata for each track in {@code tracks}, in order
     * @param calculated  false when ListenBrainz hasn't worked out this range yet
     * @param lastUpdated epoch seconds of ListenBrainz's last update of the chart, or 0
     */
    static Container topTracks(long ownerId, long targetId, String username, ListenBrainzRange range,
                               int page, int totalPages, long totalTracks, boolean calculated, long lastUpdated,
                               List<TopRecording> tracks, List<TrackMetadata> artwork) {
        List<ContainerChildComponent> components = new ArrayList<>();
        components.add(TextDisplay.of("## " + STATS_EMOJI + " Top tracks · " + range.label()
                + "\n-# " + profileLink(username) + " · " + range.description()
                + " · " + number(totalTracks) + (totalTracks == 1 ? " track" : " tracks")
                + updated(lastUpdated)));
        components.add(Separator.createDivider(Separator.Spacing.SMALL));

        if (tracks.isEmpty()) {
            components.add(TextDisplay.of(emptyRange(calculated) + " Pick another range below."));
        }

        int firstRank = (page - 1) * ListenBrainz.TRACKS_PER_PAGE + 1;
        for (int i = 0; i < tracks.size(); i++) {
            if (i > 0) {
                components.add(Separator.createInvisible(Separator.Spacing.SMALL));
            }

            TopRecording track = tracks.get(i);
            int rank = firstRank + i;
            String rankLabel = rank <= MEDALS.length ? MEDALS[rank - 1] : rank + ".";

            String text = "### " + rankLabel + " " + link(track.trackName(), ListenBrainzClient.recordingUrl(track.recordingMbid()))
                    + "\n**" + escape(track.artistName()) + "**"
                    + "\n-# " + listens(track.listenCount());
            components.add(withArtwork(artwork.get(i).artworkUrl(), text));
        }

        components.add(Separator.createDivider(Separator.Spacing.LARGE));
        components.add(rangeMenu(ownerId, targetId, range));
        if (totalPages > 1) {
            String idPrefix = ListenBrainz.BUTTON_PREFIX + ":top:%s:" + ownerId + ":" + targetId + ":" + range.code() + ":";
            components.add(pager(idPrefix, page, totalPages));
        }

        // The top track's colour, so the card matches the first thing you see
        return Container.of(components)
                .withAccentColor(artwork.isEmpty() ? Constant.LISTENBRAINZ_ORANGE : artwork.getFirst().accentColor());
    }

    // ---- top artists ----

    /**
     * The top artists card: the header and the grid image from {@link TopArtistsGrid}.
     * It has no controls; the command's options decide the range and how many artists.
     *
     * @param image      the rendered grid, or null when the range has no artists
     * @param calculated false when ListenBrainz hasn't worked out this range yet
     * @param accent     the #1 artist's photo colour
     */
    static Container topArtists(String username, ListenBrainzRange range, long totalArtists, boolean calculated, long lastUpdated,
                                List<TopArtistsGrid.Tile> tiles, FileUpload image, Color accent) {
        String shown = tiles.isEmpty() || tiles.size() >= totalArtists ? ""
                : "Top " + tiles.size() + " of ";
        List<ContainerChildComponent> components = new ArrayList<>();
        components.add(TextDisplay.of("## " + STATS_EMOJI + " Top artists · " + range.label()
                + "\n-# " + profileLink(username) + " · " + range.description()
                + " · " + shown + number(totalArtists) + (totalArtists == 1 ? " artist" : " artists")
                + updated(lastUpdated)));

        if (image == null) {
            components.add(Separator.createDivider(Separator.Spacing.SMALL));
            components.add(TextDisplay.of(emptyRange(calculated) + " Try a longer range."));
        } else {
            components.add(MediaGallery.of(MediaGalleryItem.fromFile(image).withDescription(altText(tiles))));
        }

        return Container.of(components).withAccentColor(accent);
    }

    /** Screen-reader text for the grid: "1. Artist (1,234 listens), 2. …". */
    private static String altText(List<TopArtistsGrid.Tile> tiles) {
        List<String> entries = new ArrayList<>();
        for (TopArtistsGrid.Tile tile : tiles) {
            entries.add(tile.rank() + ". " + tile.name() + " (" + listens(tile.plays()) + ")");
        }
        String text = String.join(", ", entries);
        int limit = MediaGalleryItem.MAX_DESCRIPTION_LENGTH;
        return text.length() <= limit ? text : text.substring(0, limit - 1) + "…";
    }

    private static ActionRow rangeMenu(long ownerId, long targetId, ListenBrainzRange current) {
        List<SelectOption> options = new ArrayList<>();
        for (ListenBrainzRange range : ListenBrainzRange.values()) {
            options.add(SelectOption.of(range.label(), range.code())
                    .withDescription(range.description())
                    .withDefault(range == current));
        }

        return ActionRow.of(StringSelectMenu.create(ListenBrainz.RANGE_SELECT_PREFIX + ListenBrainz.TRACKS_MENU_KEY + ":" + ownerId + ":" + targetId)
                .setPlaceholder("Change range…")
                .addOptions(options)
                .build());
    }

    /** Stats aren't live, so the header says how old they are. */
    private static String updated(long lastUpdated) {
        return lastUpdated > 0 ? " · updated " + TimeFormat.RELATIVE.format(lastUpdated * 1000) : "";
    }

    private static String emptyRange(boolean calculated) {
        return calculated
                ? "Nothing listened to in this range."
                : "ListenBrainz hasn't worked out stats for this range yet (it updates them about once a day), or there are no listens in it.";
    }

    // ---- lyrics ----

    static Container lyrics(long ownerId, LrcLibResponse song, TrackMetadata metadata, int requestedPage) {
        StringBuilder header = new StringBuilder("## ").append(escape(song.trackName))
                .append("\n**").append(escape(song.artistName)).append("**");
        if (song.albumName != null && !song.albumName.isBlank() && !song.albumName.equalsIgnoreCase(song.trackName)) {
            header.append(" · *").append(escape(song.albumName)).append('*');
        }

        List<ContainerChildComponent> components = new ArrayList<>();
        components.add(withArtwork(metadata.artworkUrl(), header.toString()));
        components.add(Separator.createDivider(Separator.Spacing.SMALL));

        List<String> pages = song.plainLyrics == null ? List.of() : lyricsPages(song.plainLyrics);
        int page = pages.isEmpty() ? 1 : Math.clamp(requestedPage, 1, pages.size());

        if (pages.isEmpty()) {
            components.add(TextDisplay.of("*This track is instrumental.*"));
        } else {
            components.add(TextDisplay.of(escapeLyrics(pages.get(page - 1))));
        }

        components.add(Separator.createDivider(Separator.Spacing.SMALL));
        components.add(TextDisplay.of("-# Lyrics from LRCLIB"));
        if (pages.size() > 1) {
            components.add(pager(ListenBrainz.BUTTON_PREFIX + ":lyr:%s:" + ownerId + ":" + song.id + ":", page, pages.size()));
        }

        return Container.of(components).withAccentColor(metadata.accentColor());
    }

    /** Splits lyrics into pages, breaking between verses where it can, then between lines. */
    static List<String> lyricsPages(String lyrics) {
        List<String> pages = new ArrayList<>();
        String rest = lyrics.strip();

        while (!rest.isEmpty()) {
            if (rest.length() <= LYRICS_PAGE_LIMIT) {
                pages.add(rest);
                break;
            }

            int split = rest.lastIndexOf("\n\n", LYRICS_PAGE_LIMIT);
            // Only break on a verse if it doesn't leave the page mostly empty
            if (split < LYRICS_PAGE_LIMIT / 2) {
                split = rest.lastIndexOf('\n', LYRICS_PAGE_LIMIT);
            }
            if (split <= 0) {
                split = LYRICS_PAGE_LIMIT;
            }

            pages.add(rest.substring(0, split).strip());
            rest = rest.substring(split).strip();
        }

        return pages;
    }

    // ---- linking ----

    /** The ephemeral reply after a successful /fm link. */
    static Container linked(String username, long totalListens) {
        String text = "## ListenBrainz linked"
                + "\nYou're linked as " + profileLink(username) + " (" + listens(totalListens) + ")."
                + "\nYou can use `/fm now`, `/fm top tracks`, `/fm top artists` and `/fm lyrics`."
                + "\n-# Top charts are worked out by ListenBrainz about once a day, so new listens show up there later. `/fm unlink` removes the link.";
        return Container.of(TextDisplay.of(text)).withAccentColor(Constant.LISTENBRAINZ_ORANGE);
    }

    /** What to do when someone runs a stats command without a linked account. */
    static Container linkPrompt() {
        String text = "## Connect ListenBrainz"
                + "\nRun `/fm link` with your ListenBrainz username to use `/fm`."
                + "\n-# No account yet? Sign up at [listenbrainz.org](https://listenbrainz.org/) and connect your music player."
                + " You can import your Last.fm history from ListenBrainz's settings.";
        return Container.of(TextDisplay.of(text)).withAccentColor(Constant.LISTENBRAINZ_ORANGE);
    }

    // ---- shared ----

    /**
     * First / previous / page count / next / last. Each action gets its own ID
     * since Discord needs IDs unique within a message, and on page 2 both
     * "first" and "previous" point at page 1.
     *
     * @param idFormat a custom ID with {@code %s} where the action goes; the page number is appended
     */
    private static ActionRow pager(String idFormat, int page, int totalPages) {
        return ActionRow.of(
                Button.secondary(String.format(idFormat, "first") + 1, Emoji.fromUnicode("U+23EA")).withDisabled(page == 1),
                Button.secondary(String.format(idFormat, "prev") + (page - 1), "Previous").withDisabled(page == 1),
                Button.secondary(String.format(idFormat, "page") + page, number(page) + " / " + number(totalPages)).withDisabled(true),
                Button.secondary(String.format(idFormat, "next") + (page + 1), "Next").withDisabled(page >= totalPages),
                Button.secondary(String.format(idFormat, "last") + totalPages, Emoji.fromUnicode("U+23E9")).withDisabled(page >= totalPages));
    }

    private static ContainerChildComponent withArtwork(String artworkUrl, String text) {
        return artworkUrl == null
                ? TextDisplay.of(text)
                : Section.of(Thumbnail.fromUrl(artworkUrl), TextDisplay.of(text));
    }

    static String profileLink(String username) {
        return link(username, ListenBrainzClient.profileUrl(username));
    }

    /** A masked link whose text can't break out of the brackets. */
    private static String link(String text, String url) {
        String label = escape(text).replace("[", "\\[").replace("]", "\\]");
        if (url == null) return label;
        // Parentheses and asterisks would end the link early or start italics
        return "[" + label + "](" + url.replace("(", "%28").replace(")", "%29").replace("*", "%2A") + ")";
    }

    private static String escape(String text) {
        if (text == null) return "";
        String trimmed = text.length() > NAME_LIMIT ? text.substring(0, NAME_LIMIT - 1) + "…" : text;
        // Escape every markdown character, not just complete pairs: "B*Witched" inside **bold** breaks it otherwise
        return MarkdownSanitizer.escape(trimmed, true);
    }

    /** Escapes markdown in lyrics, including line starts Discord would turn into headings, quotes or lists. */
    private static String escapeLyrics(String lyrics) {
        StringBuilder escaped = new StringBuilder();
        for (String line : MarkdownSanitizer.escape(lyrics, true).split("\n", -1)) {
            if (!line.isEmpty() && "#>-".indexOf(line.charAt(0)) >= 0) {
                escaped.append('\\');
            }
            escaped.append(line).append('\n');
        }
        return escaped.toString().stripTrailing();
    }

    private static String listens(long count) {
        return number(count) + (count == 1 ? " listen" : " listens");
    }

    static String number(long value) {
        return String.format(Locale.US, "%,d", value);
    }

    private static String formatDuration(long millis) {
        long totalSeconds = millis / 1000;
        return String.format("%d:%02d", totalSeconds / 60, totalSeconds % 60);
    }
}
