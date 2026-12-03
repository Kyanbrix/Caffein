package com.github.kyanbrix.config.database;

import com.github.kyanbrix.Caffein;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

public class UserRepository {


    private static final Logger log = LoggerFactory.getLogger(UserRepository.class);

    /** Set once the listenbrainz table is known to exist, so it's only created once per run. */
    private static volatile boolean listenBrainzTableReady;


    /** Links a Discord user to a ListenBrainz account, replacing any earlier link. */
    public void saveListenBrainzUser(long userid, String username) throws SQLException {

        try (Connection connection = Caffein.getInstance().getConnection()) {
            ensureListenBrainzTable(connection);

            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO listenbrainz (userid, username) VALUES (?, ?)
                    ON CONFLICT (userid) DO UPDATE SET username = EXCLUDED.username, linked_at = now()""")) {
                statement.setLong(1, userid);
                statement.setString(2, username);
                statement.executeUpdate();
                log.info("User {} linked ListenBrainz as {}", userid, username);
            }
        }

    }

    /** Removes a user's ListenBrainz link; returns whether they had one. */
    public boolean deleteListenBrainzLink(long userid) throws SQLException {

        try (Connection connection = Caffein.getInstance().getConnection()) {
            ensureListenBrainzTable(connection);

            try (PreparedStatement statement = connection.prepareStatement("DELETE FROM listenbrainz WHERE userid = ?")) {
                statement.setLong(1, userid);
                return statement.executeUpdate() > 0;
            }
        }

    }

    /** The user's linked ListenBrainz name, or null if they haven't linked one (or the lookup failed). */
    public String getListenBrainzUsername(long userid) {

        try (Connection connection = Caffein.getInstance().getConnection()) {
            ensureListenBrainzTable(connection);

            try (PreparedStatement statement = connection.prepareStatement("SELECT username FROM listenbrainz WHERE userid = ?")) {
                statement.setLong(1, userid);

                try (ResultSet resultSet = statement.executeQuery()) {
                    return resultSet.next() ? resultSet.getString("username") : null;
                }
            }

        } catch (SQLException e) {
            log.error("Failed to look up the ListenBrainz link of {}", userid, e);
        }

        return null;
    }

    private static void ensureListenBrainzTable(Connection connection) throws SQLException {
        if (listenBrainzTableReady) return;

        try (Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS listenbrainz (
                        userid    BIGINT PRIMARY KEY,
                        username  TEXT NOT NULL,
                        linked_at TIMESTAMPTZ NOT NULL DEFAULT now()
                    )""");
        }
        listenBrainzTableReady = true;
    }

}
