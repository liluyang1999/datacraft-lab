package com.example.datacraft.desktop.store;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Base64;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * One unresolved run ID per connection, Airflow endpoint, account and DAG. The existing key-value
 * store is readable by both Windows rehearsal builds. Neither configuration nor note is saved.
 */
public final class TriggerRepository {
  private final LocalStore store;

  public TriggerRepository(LocalStore store) {
    this.store = store;
  }

  private static String prefix(long profileId) {
    return "airflow.pending." + profileId + ".";
  }

  private static String key(Profile profile, String dagId) {
    return prefix(profile.id())
        + encode(profile.airflowUrl().toString().replaceAll("/+$", ""))
        + "."
        + encode(profile.airflowUser())
        + "."
        + encode(dagId);
  }

  private static String encode(String field) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(field.getBytes(StandardCharsets.UTF_8));
  }

  public CompletableFuture<Optional<String>> find(Profile profile, String dagId) {
    return store.submit(connection -> find(connection, key(profile, dagId)));
  }

  private static Optional<String> find(Connection connection, String key) throws SQLException {
    try (var query = connection.prepareStatement("SELECT value FROM settings WHERE key = ?")) {
      query.setString(1, key);
      try (var result = query.executeQuery()) {
        if (!result.next()) {
          return Optional.empty();
        }
        String id = result.getString(1);
        if (!id.matches("manual__datacraft_[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
          throw new SQLException("Invalid pending trigger identity");
        }
        return Optional.of(id);
      }
    }
  }

  /** Only the transaction that inserts a fresh ID can authorize a POST. */
  public CompletableFuture<String> reserve(Profile profile, String dagId, String id) {
    return store.transaction(
        connection -> {
          String key = key(profile, dagId);
          try (var insert =
              connection.prepareStatement(
                  "INSERT INTO settings(key, value, updated_at) SELECT ?, ?, ? FROM profiles"
                      + " WHERE id = ? AND airflow_url = ? AND airflow_user = ? ON CONFLICT(key) DO NOTHING")) {
            insert.setString(1, key);
            insert.setString(2, id);
            insert.setLong(3, System.currentTimeMillis());
            insert.setLong(4, profile.id());
            insert.setString(5, profile.airflowUrl().toString());
            insert.setString(6, profile.airflowUser());
            if (insert.executeUpdate() == 1) {
              return id;
            }
            return find(connection, key).orElseThrow(() -> new SQLException("Connection changed"));
          }
        });
  }

  public CompletableFuture<Boolean> forget(Profile profile, String dagId, String id) {
    return store.transaction(
        connection -> {
          try (var delete =
              connection.prepareStatement("DELETE FROM settings WHERE key = ? AND value = ?")) {
            delete.setString(1, key(profile, dagId));
            delete.setString(2, id);
            return delete.executeUpdate() == 1;
          }
        });
  }

  static void removeProfile(Connection connection, long profileId) throws SQLException {
    try (var delete = connection.prepareStatement("DELETE FROM settings WHERE key GLOB ?")) {
      delete.setString(1, prefix(profileId) + "*");
      delete.executeUpdate();
    }
  }
}
