package com.example.datacraft.desktop.service;

import com.example.datacraft.desktop.api.AirflowClient;
import com.example.datacraft.desktop.api.EngineClient;
import com.example.datacraft.desktop.api.HttpTransport;
import com.example.datacraft.desktop.store.Profile;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The active connection: one profile, its secrets and the two clients built from them. Secrets of a
 * profile that does not remember them live only here, for this run of the app.
 *
 * <p>A {@link Connection} stands for one set of addresses and credentials. While those stay the
 * same it stays the same object, whatever its profile is called: a running job, an open log and
 * every draft belong to it and must survive a new name.
 */
public final class Session {

  /** The clients of the active profile. */
  public record Connection(Profile profile, EngineClient engine, AirflowClient airflow) {}

  private final HttpTransport transport;
  private final Clock clock;
  private final List<Consumer<Optional<Connection>>> listeners = new CopyOnWriteArrayList<>();
  private final List<Consumer<Profile>> labelListeners = new CopyOnWriteArrayList<>();
  private volatile Connection current;
  private volatile Profile profile;
  private volatile Profile.Secrets secrets;

  public Session(HttpTransport transport, Clock clock) {
    this.transport = transport;
    this.clock = clock;
  }

  public Optional<Connection> current() {
    return Optional.ofNullable(current);
  }

  /** The active profile with its latest name; {@link Connection#profile} keeps the first one. */
  public Optional<Profile> profile() {
    return Optional.ofNullable(profile);
  }

  /**
   * Makes the profile active with these secrets and tells every listener. If it is active with the
   * same addresses, user and secrets already, only its label changes.
   */
  public void activate(Profile profile, Profile.Secrets secrets) {
    Profile before = this.profile;
    boolean same = before != null && connectsAlike(before, profile) && secrets.equals(this.secrets);
    this.profile = profile;
    this.secrets = secrets;
    if (same) {
      labelListeners.forEach(listener -> listener.accept(profile));
      return;
    }
    current =
        new Connection(
            profile,
            new EngineClient(transport, profile.engineUrl(), secrets.engineToken()),
            new AirflowClient(
                transport,
                profile.airflowUrl(),
                profile.airflowUser(),
                secrets.airflowPassword(),
                clock));
    listeners.forEach(listener -> listener.accept(Optional.of(current)));
  }

  private static boolean connectsAlike(Profile one, Profile other) {
    return one.id() == other.id()
        && one.engineUrl().equals(other.engineUrl())
        && one.airflowUrl().equals(other.airflowUrl())
        && one.airflowUser().equals(other.airflowUser());
  }

  /** No active profile, e.g. after the active one was deleted. */
  public void clear() {
    current = null;
    profile = null;
    secrets = null;
    listeners.forEach(listener -> listener.accept(Optional.empty()));
  }

  public void subscribe(Consumer<Optional<Connection>> listener) {
    listeners.add(listener);
  }

  /** Called when the active profile was renamed without changing what it connects to. */
  public void subscribeLabel(Consumer<Profile> listener) {
    labelListeners.add(listener);
  }
}
