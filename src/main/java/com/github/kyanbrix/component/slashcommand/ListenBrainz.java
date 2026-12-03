package com.github.kyanbrix.component.slashcommand;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.kyanbrix.Caffein;
import com.github.kyanbrix.api.listenbrainz.Listen;
import com.github.kyanbrix.api.listenbrainz.ListenBrainzClient;
import com.github.kyanbrix.api.listenbrainz.ListenBrainzException;
import com.github.kyanbrix.api.listenbrainz.ListenBrainzRange;
import com.github.kyanbrix.api.listenbrainz.StatsPage;
import com.github.kyanbrix.api.listenbrainz.TopArtist;
import com.github.kyanbrix.api.listenbrainz.TopRecording;
import com.github.kyanbrix.api.lyrics.LrcLibClient;
import com.github.kyanbrix.component.slashcommand.data.TrackMetadata;
import com.github.kyanbrix.component.slashcommand.responses.LrcLibResponse;
import com.github.kyanbrix.config.database.UserRepository;
import com.github.kyanbrix.utils.ArtistImageFinder;
import com.github.kyanbrix.utils.Constant;
import com.github.kyanbrix.utils.ImageColorExtractor;
import net.dv8tion.jda.api.components.container.Container;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.interactions.IntegrationType;
import net.dv8tion.jda.api.interactions.InteractionContextType;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.SlashCommandInteraction;
import net.dv8tion.jda.api.interactions.commands.build.CommandData;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData;
import net.dv8tion.jda.api.interactions.commands.build.SubcommandGroupData;
import net.dv8tion.jda.api.utils.FileUpload;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/**
 * /fm: ListenBrainz stats for a linked account. {@code now}, {@code top tracks},
 * {@code top artists} and {@code lyrics} work for yourself or another linked
 * user; {@code link} and {@code unlink} manage your own link. ListenBrainz reads
 * are public and need no token, so linking is just saving a username.
 */
public class ListenBrainz implements ISlash {

    private static final Logger log = LoggerFactory.getLogger(ListenBrainz.class);

    /**
     * First part of the pager buttons' custom IDs:
     * {@code fm:top:<action>:<ownerId>:<targetId>:<range>:<page>} for top tracks, and
     * {@code fm:lyr:<action>:<ownerId>:<lrclibId>:<page>}.
     */
    public static final String BUTTON_PREFIX = "fm";
    /**
     * Custom ID prefix of the top tracks range menu: {@code fm-period:tracks:<ownerId>:<targetId>}.
     * Menus from the Last.fm days use the same prefix; their values aren't ranges, so they report as expired.
     */
    public static final String RANGE_SELECT_PREFIX = "fm-period:";
    static final String TRACKS_MENU_KEY = "tracks";

    static final int TRACKS_PER_PAGE = 5;
    static final int DEFAULT_ARTIST_COUNT = 9;
    static final int MAX_ARTIST_COUNT = 12;
    private static final ListenBrainzRange DEFAULT_RANGE = ListenBrainzRange.THIS_MONTH;

    /** ListenBrainz usernames are MusicBrainz account names: no slashes, at most 64 characters. */
    private static final Pattern USERNAME = Pattern.compile("[^/\\s][^/]{0,63}");

    private static final String NOT_OWNER = "Only the person who ran this command can use these controls.";
    private static final String EXPIRED = "These controls have expired. Run the command again.";

    private static final UserRepository repository = new UserRepository();

    /** User and range to their top song by each artist; see {@link #topSongByArtist}. */
    private static final Cache<String, Map<String, String>> TOP_SONGS = Caffeine.newBuilder()
            .maximumSize(500)
            .expireAfterWrite(Duration.ofMinutes(15))
            .build();

    @Override
    public void execute(@NonNull SlashCommandInteraction event) {
        String group = event.getSubcommandGroup();
        String name = event.getSubcommandName();

        if ("top".equals(group)) {
            switch (name == null ? "" : name) {
                case "tracks" -> topTracks(event);
                case "artists" -> topArtists(event);
                default -> event.reply("Unknown subcommand.").setEphemeral(true).queue();
            }
            return;
        }

        switch (name == null ? "" : name) {
            case "now" -> nowPlaying(event);
            case "lyrics" -> lyrics(event);
            case "link" -> link(event);
            case "unlink" -> unlink(event);
            default -> event.reply("Unknown subcommand.").setEphemeral(true).queue();
        }
    }

    @Override
    public @NonNull CommandData getCommandData() {
        OptionData user = new OptionData(OptionType.USER, "user", "Whose stats to show (you by default)", false);

        OptionData range = new OptionData(OptionType.STRING, "range", "Which time range to rank (this month by default)", false);
        for (ListenBrainzRange value : ListenBrainzRange.values()) {
            range.addChoice(value.label(), value.code());
        }

        OptionData artistCount = new OptionData(OptionType.INTEGER, "count",
                "How many artists to show (1-" + MAX_ARTIST_COUNT + ", " + DEFAULT_ARTIST_COUNT + " by default)", false)
                .setRequiredRange(1, MAX_ARTIST_COUNT);

        OptionData username = new OptionData(OptionType.STRING, "username", "Your ListenBrainz username", true)
                .setMaxLength(64);

        return Commands.slash("fm", "Your ListenBrainz stats")
                .addSubcommands(
                        new SubcommandData("now", "Show what's playing now, or the last played track").addOptions(user),
                        new SubcommandData("lyrics", "Show the lyrics of what's playing now").addOptions(user),
                        new SubcommandData("link", "Connect your ListenBrainz account").addOptions(username),
                        new SubcommandData("unlink", "Disconnect your ListenBrainz account"))
                .addSubcommandGroups(new SubcommandGroupData("top", "Most played music")
                        .addSubcommands(
                                new SubcommandData("tracks", "Your most played tracks").addOptions(range, user),
                                new SubcommandData("artists", "Your most played artists, as a picture grid").addOptions(range, artistCount, user)))
                .setIntegrationTypes(IntegrationType.USER_INSTALL, IntegrationType.GUILD_INSTALL)
                .setContexts(InteractionContextType.GUILD, InteractionContextType.PRIVATE_CHANNEL);
    }

    // ---- subcommands ----

    private void nowPlaying(SlashCommandInteraction event) {
        Target target = resolveTarget(event);
        if (target == null) return;

        event.deferReply().queue();
        runAsync(event.getHook(), target.username(), () -> {
            Listen listen = latestListen(target.username());
            if (listen == null) {
                event.getHook().sendMessage(noListens(target.username())).queue();
                return;
            }

            long total = ListenBrainzClient.listenCount(target.username());
            TrackMetadata metadata = TrackMetadataCache.getOrFetchMetadata(listen.artistName(), listen.trackName(), listen.coverArtUrl());

            Container card = ListenBrainzViews.nowPlaying(target.username(), listen, metadata, total);
            event.getHook().sendMessageComponents(card).useComponentsV2().queue();
        });
    }

    private void topTracks(SlashCommandInteraction event) {
        Target target = resolveTarget(event);
        if (target == null) return;

        ListenBrainzRange range = rangeOption(event);
        long ownerId = event.getUser().getIdLong();

        event.deferReply().queue();
        runAsync(event.getHook(), target.username(), () -> {
            Container page = topTracksPage(ownerId, target.discordId(), target.username(), range, 1);
            event.getHook().sendMessageComponents(page).useComponentsV2().queue();
        });
    }

    /** A one-off picture card: no pager or range menu, the options decide everything. */
    private void topArtists(SlashCommandInteraction event) {
        Target target = resolveTarget(event);
        if (target == null) return;

        ListenBrainzRange range = rangeOption(event);
        int count = Math.clamp(event.getOption("count", DEFAULT_ARTIST_COUNT, OptionMapping::getAsInt), 1, MAX_ARTIST_COUNT);

        event.deferReply().queue();
        runAsync(event.getHook(), target.username(), () -> {
            // The grid image is attached through its media gallery item
            Container card = topArtistsCard(target.username(), range, count);
            event.getHook().sendMessageComponents(card).useComponentsV2().queue();
        });
    }

    private static ListenBrainzRange rangeOption(SlashCommandInteraction event) {
        ListenBrainzRange range = ListenBrainzRange.fromCode(event.getOption("range", DEFAULT_RANGE.code(), OptionMapping::getAsString));
        return range != null ? range : DEFAULT_RANGE;
    }

    private void lyrics(SlashCommandInteraction event) {
        Target target = resolveTarget(event);
        if (target == null) return;

        long ownerId = event.getUser().getIdLong();

        event.deferReply().queue();
        runAsync(event.getHook(), target.username(), () -> {
            Listen listen = latestListen(target.username());
            if (listen == null) {
                event.getHook().sendMessage(noListens(target.username())).queue();
                return;
            }

            Optional<LrcLibResponse> song = LrcLibClient.search(listen.trackName(), listen.artistName());
            if (song.isEmpty()) {
                event.getHook().sendMessage("Couldn't find lyrics for **" + MarkdownSanitizer.escape(listen.trackName(), true)
                        + "** by **" + MarkdownSanitizer.escape(listen.artistName(), true) + "**.").queue();
                return;
            }

            // Keyed by LRCLIB's names so paging finds the same artwork in the cache
            TrackMetadata metadata = TrackMetadataCache.getOrFetchMetadata(song.get().artistName, song.get().trackName, listen.coverArtUrl());
            event.getHook().sendMessageComponents(ListenBrainzViews.lyrics(ownerId, song.get(), metadata, 1)).useComponentsV2().queue();
        });
    }

    private void link(SlashCommandInteraction event) {
        String input = event.getOption("username", "", OptionMapping::getAsString).strip();
        // People paste their profile link or "@name"
        input = input.replaceFirst("^(https?://)?(www\\.)?listenbrainz\\.org/user/", "").replaceFirst("/+$", "").replaceFirst("^@", "");
        if (!USERNAME.matcher(input).matches()) {
            event.reply("That doesn't look like a ListenBrainz username.").setEphemeral(true).queue();
            return;
        }

        long userId = event.getUser().getIdLong();
        String requested = input;
        event.deferReply(true).queue();
        InteractionHook hook = event.getHook();
        Caffein.getInstance().getExecutorService().submit(() -> {
            try {
                String username = ListenBrainzClient.findUser(requested);
                if (username == null) {
                    hook.sendMessage("ListenBrainz has no user called **" + MarkdownSanitizer.escape(requested, true)
                            + "**. Check the spelling on your profile page.").queue();
                    return;
                }

                long total = ListenBrainzClient.listenCount(username);
                repository.saveListenBrainzUser(userId, username);
                hook.sendMessageComponents(ListenBrainzViews.linked(username, total)).useComponentsV2().queue();
            } catch (ListenBrainzException e) {
                log.warn("ListenBrainz lookup of '{}' failed (code {}): {}", requested, e.getCode(), e.getMessage());
                hook.sendMessage(e.getCode() == ListenBrainzException.RATE_LIMITED
                        ? e.userMessage(requested)
                        : "Couldn't reach ListenBrainz right now. Try again in a bit.").queue();
            } catch (SQLException e) {
                log.error("Failed to save the ListenBrainz link of {}", userId, e);
                hook.sendMessage("Couldn't save the link right now. Try again in a bit.").queue();
            }
        });
    }

    private void unlink(SlashCommandInteraction event) {
        try {
            boolean removed = repository.deleteListenBrainzLink(event.getUser().getIdLong());
            event.reply(removed
                            ? "Your ListenBrainz account is no longer linked. Use `/fm link` to connect one again."
                            : "You don't have a ListenBrainz account linked.")
                    .setEphemeral(true)
                    .queue();
        } catch (SQLException e) {
            log.error("Failed to unlink ListenBrainz for {}", event.getUser().getIdLong(), e);
            event.reply("Couldn't unlink your account right now. Try again in a bit.").setEphemeral(true).queue();
        }
    }

    // ---- buttons and menu, routed here from ButtonManager and StringSelectionComponent ----

    public static void handleButton(ButtonInteractionEvent event) {
        String[] parts = event.getComponentId().split(":");
        Long ownerId = parts.length > 3 ? parseLong(parts[3]) : null;
        if (ownerId == null) {
            event.reply(EXPIRED).setEphemeral(true).queue();
            return;
        }
        if (event.getUser().getIdLong() != ownerId) {
            event.reply(NOT_OWNER).setEphemeral(true).queue();
            return;
        }

        switch (parts[1]) {
            case "top" -> {
                Long targetId = parts.length == 7 ? parseLong(parts[4]) : null;
                ListenBrainzRange range = parts.length == 7 ? ListenBrainzRange.fromCode(parts[5]) : null;
                Long page = parts.length == 7 ? parseLong(parts[6]) : null;
                if (targetId == null || range == null || page == null || page < 1) {
                    event.reply(EXPIRED).setEphemeral(true).queue();
                    return;
                }

                event.deferEdit().queue();
                editTopTracks(event.getHook(), ownerId, targetId, range, page.intValue());
            }
            case "lyr" -> {
                Long songId = parts.length == 6 ? parseLong(parts[4]) : null;
                Long page = parts.length == 6 ? parseLong(parts[5]) : null;
                if (songId == null || page == null || page < 1) {
                    event.reply(EXPIRED).setEphemeral(true).queue();
                    return;
                }

                event.deferEdit().queue();
                InteractionHook hook = event.getHook();
                runAsync(hook, null, () -> {
                    Optional<LrcLibResponse> song = LrcLibClient.get(songId.intValue());
                    if (song.isEmpty()) {
                        hook.sendMessage("LRCLIB doesn't have these lyrics anymore.").setEphemeral(true).queue();
                        return;
                    }
                    TrackMetadata metadata = TrackMetadataCache.getOrFetchMetadata(song.get().artistName, song.get().trackName, null);
                    hook.editOriginalComponents(ListenBrainzViews.lyrics(ownerId, song.get(), metadata, page.intValue())).useComponentsV2().queue();
                });
            }
            default -> event.reply(EXPIRED).setEphemeral(true).queue();
        }
    }

    /** The top tracks range menu: shows page 1 of the chosen range. */
    public static void handleRangeSelect(StringSelectInteractionEvent event) {
        String[] parts = event.getComponentId().substring(RANGE_SELECT_PREFIX.length()).split(":");
        boolean tracks = parts.length == 3 && TRACKS_MENU_KEY.equals(parts[0]);
        Long ownerId = tracks ? parseLong(parts[1]) : null;
        Long targetId = tracks ? parseLong(parts[2]) : null;
        ListenBrainzRange range = event.getValues().isEmpty() ? null : ListenBrainzRange.fromCode(event.getValues().getFirst());
        if (ownerId == null || targetId == null || range == null) {
            event.reply(EXPIRED).setEphemeral(true).queue();
            return;
        }
        if (event.getUser().getIdLong() != ownerId) {
            event.reply(NOT_OWNER).setEphemeral(true).queue();
            return;
        }

        event.deferEdit().queue();
        editTopTracks(event.getHook(), ownerId, targetId, range, 1);
    }

    private static void editTopTracks(InteractionHook hook, long ownerId, long targetId, ListenBrainzRange range, int page) {
        Caffein.getInstance().getExecutorService().submit(() -> {
            String username = repository.getListenBrainzUsername(targetId);
            if (username == null) {
                hook.sendMessage("That ListenBrainz account isn't linked anymore.").setEphemeral(true).queue();
                return;
            }
            runTask(hook, username, () ->
                    hook.editOriginalComponents(topTracksPage(ownerId, targetId, username, range, page)).useComponentsV2().queue());
        });
    }

    // ---- data ----

    /**
     * One page of top tracks, with artwork fetched in parallel. A page past the
     * end (the chart shrank since the buttons were made) shows the last page.
     */
    private static Container topTracksPage(long ownerId, long targetId, String username, ListenBrainzRange range, int page) throws ListenBrainzException {
        StatsPage<TopRecording> stats = ListenBrainzClient.topRecordings(username, range, (page - 1) * TRACKS_PER_PAGE, TRACKS_PER_PAGE);

        List<TopRecording> tracks = stats.items();
        int totalPages = (int) Math.max(1, (stats.total() + TRACKS_PER_PAGE - 1) / TRACKS_PER_PAGE);

        if (tracks.isEmpty() && page > totalPages) {
            return topTracksPage(ownerId, targetId, username, range, totalPages);
        }

        List<CompletableFuture<TrackMetadata>> artwork = tracks.stream()
                .map(track -> CompletableFuture.supplyAsync(() -> TrackMetadataCache.getOrFetchMetadata(
                        track.artistName(), track.trackName(), track.coverArtUrl()),
                        Caffein.getInstance().getExecutorService()))
                .toList();

        return ListenBrainzViews.topTracks(ownerId, targetId, username, range, page, totalPages, stats.total(),
                stats.calculated(), stats.lastUpdated(), tracks, artwork.stream().map(CompletableFuture::join).toList());
    }

    /**
     * The user's top {@code count} artists as a grid image. ListenBrainz has no
     * artist photos, so they're found and downloaded in parallel; a missing one
     * becomes an initials tile.
     */
    private static Container topArtistsCard(String username, ListenBrainzRange range, int count) throws Exception {
        StatsPage<TopArtist> stats = ListenBrainzClient.topArtists(username, range, 0, count);
        List<TopArtist> artists = stats.items();

        if (artists.isEmpty()) {
            return ListenBrainzViews.topArtists(username, range, stats.total(), stats.calculated(), stats.lastUpdated(),
                    List.of(), null, Constant.LISTENBRAINZ_ORANGE);
        }

        Map<String, String> songs = topSongByArtist(username, range);

        List<CompletableFuture<TopArtistsGrid.Tile>> tileFutures = new ArrayList<>();
        for (int i = 0; i < artists.size(); i++) {
            TopArtist artist = artists.get(i);
            int rank = i + 1;
            tileFutures.add(CompletableFuture.supplyAsync(() -> {
                ArtistImageFinder.ResolvedArtist resolved = ArtistImageFinder.resolve(
                        artist.name(), artist.mbid(), songs.get(artist.name()));
                BufferedImage photo = resolved.photoUrl() == null ? null : ArtistImageFinder.download(resolved.photoUrl());
                return new TopArtistsGrid.Tile(rank, resolved.name(), artist.listenCount(), photo);
            }, Caffein.getInstance().getExecutorService()));
        }
        List<TopArtistsGrid.Tile> tiles = tileFutures.stream().map(CompletableFuture::join).toList();

        Color accent = ImageColorExtractor.getColor(tiles.getFirst().photo());
        FileUpload image = FileUpload.fromData(TopArtistsGrid.render(tiles), "top-artists-" + range.code() + ".jpg");

        return ListenBrainzViews.topArtists(username, range, stats.total(), stats.calculated(), stats.lastUpdated(),
                tiles, image, accent != null ? accent : Constant.LISTENBRAINZ_ORANGE);
    }

    /**
     * The user's most played song by each artist in this range, keyed by artist
     * name (the whole credit and each credited artist). {@link ArtistImageFinder}
     * uses it to check it has the right artist when only a name is known. One
     * request, kept a few minutes. Empty if the request fails.
     */
    private static Map<String, String> topSongByArtist(String username, ListenBrainzRange range) {
        String key = username + "\u0000" + range.code();
        Map<String, String> cached = TOP_SONGS.getIfPresent(key);
        if (cached != null) {
            return cached;
        }

        Map<String, String> songs = new HashMap<>();
        try {
            // Most played first, so the first song per artist is their top one
            for (TopRecording track : ListenBrainzClient.topRecordings(username, range, 0, ListenBrainzClient.MAX_STATS_COUNT).items()) {
                if (track.trackName() == null) continue;
                if (track.artistName() != null) songs.putIfAbsent(track.artistName(), track.trackName());
                for (String credited : track.creditedNames()) {
                    songs.putIfAbsent(credited, track.trackName());
                }
            }
        } catch (ListenBrainzException e) {
            log.warn("Couldn't load {}'s top songs to identify artists: {}", username, e.getMessage());
            return songs;
        }

        TOP_SONGS.put(key, songs);
        return songs;
    }

    /** What's playing now, or else the last listen; null if the user has never listened to anything. */
    private static Listen latestListen(String username) throws ListenBrainzException {
        Listen playing = ListenBrainzClient.playingNow(username);
        return playing != null ? playing : ListenBrainzClient.latestListen(username);
    }

    // ---- helpers ----

    private record Target(long discordId, String username) {}

    /**
     * The user whose stats to show and their ListenBrainz name. When they haven't
     * linked an account this replies (ephemerally, before any defer) and returns null.
     */
    private static Target resolveTarget(SlashCommandInteraction event) {
        User user = event.getOption("user", event.getUser(), OptionMapping::getAsUser);
        boolean self = user.getIdLong() == event.getUser().getIdLong();

        if (user.isBot()) {
            event.reply("Bots don't listen to music.").setEphemeral(true).queue();
            return null;
        }

        String username = repository.getListenBrainzUsername(user.getIdLong());
        if (username != null) {
            return new Target(user.getIdLong(), username);
        }

        if (self) {
            event.replyComponents(ListenBrainzViews.linkPrompt()).useComponentsV2().setEphemeral(true).queue();
        } else {
            event.reply("**" + MarkdownSanitizer.escape(user.getEffectiveName(), true) + "** hasn't linked a ListenBrainz account yet.")
                    .setEphemeral(true)
                    .queue();
        }
        return null;
    }

    private static String noListens(String username) {
        return "**" + MarkdownSanitizer.escape(username, true) + "** hasn't listened to anything on ListenBrainz yet.";
    }

    @FunctionalInterface
    private interface Task {
        void run() throws Exception;
    }

    /** Runs ListenBrainz work off the event thread and always answers the hook, even when it fails. */
    private static void runAsync(InteractionHook hook, String username, Task task) {
        Caffein.getInstance().getExecutorService().submit(() -> runTask(hook, username, task));
    }

    private static void runTask(InteractionHook hook, String username, Task task) {
        try {
            task.run();
        } catch (ListenBrainzException e) {
            log.warn("ListenBrainz call for {} failed (code {}): {}", username, e.getCode(), e.getMessage());
            hook.sendMessage(e.userMessage(username)).setEphemeral(true).queue();
        } catch (Exception e) {
            log.error("/fm failed for {}", username, e);
            hook.sendMessage("Something went wrong. Try again in a bit.").setEphemeral(true).queue();
        }
    }

    private static Long parseLong(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
