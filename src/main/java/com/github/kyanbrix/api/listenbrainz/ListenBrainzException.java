package com.github.kyanbrix.api.listenbrainz;

/**
 * A failed ListenBrainz call. Errors come back as {@code {"code": 404, "error": "..."}}
 * with the same HTTP status, so the code here is that status.
 */
public class ListenBrainzException extends Exception {

    /** No status from ListenBrainz, e.g. the request never reached it or the body wasn't JSON. */
    public static final int UNKNOWN = -1;
    public static final int NOT_FOUND = 404;
    public static final int RATE_LIMITED = 429;

    private final int code;

    public ListenBrainzException(int code, String message) {
        super(message);
        this.code = code;
    }

    public ListenBrainzException(String message, Throwable cause) {
        super(message, cause);
        this.code = UNKNOWN;
    }

    public int getCode() { return code; }

    /** A message that's fine to show to the user who ran the command. */
    public String userMessage(String username) {
        return switch (code) {
            // A linked user that 404s has deleted or renamed their account
            case NOT_FOUND -> "ListenBrainz doesn't know the user **" + username
                    + "** anymore. If the account was renamed, relink it with `/fm link`.";
            case RATE_LIMITED -> "ListenBrainz is rate limiting the bot right now. Try again in a minute.";
            default -> "Couldn't reach ListenBrainz right now. Try again in a bit.";
        };
    }
}
