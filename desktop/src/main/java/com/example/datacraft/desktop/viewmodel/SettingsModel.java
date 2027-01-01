package com.example.datacraft.desktop.viewmodel;

import com.example.datacraft.desktop.api.HttpTransport;
import com.example.datacraft.desktop.app.AppPaths;
import com.example.datacraft.desktop.app.Preferences;
import com.example.datacraft.desktop.service.Declined;
import com.example.datacraft.desktop.service.Messages;
import com.example.datacraft.desktop.service.ProfileService;
import com.example.datacraft.desktop.service.ProfileService.TestResult;
import com.example.datacraft.desktop.service.Session;
import com.example.datacraft.desktop.store.LocalCache;
import com.example.datacraft.desktop.store.Profile;
import com.example.datacraft.desktop.store.ProfileRepository;
import com.example.datacraft.desktop.util.Formats;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.LongProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyLongProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleLongProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

/** Settings: connection profiles, appearance, refresh, and the local data in ~/.datacraft. */
public final class SettingsModel {

  private static final String TOKEN_UNREADABLE = "保存的引擎令牌无法解密。重新输入后保存。";
  private static final String PASSWORD_UNREADABLE = "保存的 Airflow 口令无法解密。重新输入后保存。";

  /** The fields that are checked before a connection is saved or tested. */
  public enum Field {
    NAME,
    ENGINE_URL,
    ENGINE_TOKEN,
    AIRFLOW_URL,
    AIRFLOW_PASSWORD
  }

  /** What is typed in the connection form. */
  private record Form(
      String name,
      String engineUrl,
      String engineToken,
      String airflowUrl,
      String airflowUser,
      String airflowPassword,
      boolean remember) {
    static final Form EMPTY = new Form("", "", "", "", "", "", true);

    Form withSecrets(String token, String password) {
      return new Form(name, engineUrl, token, airflowUrl, airflowUser, password, remember);
    }
  }

  private final ProfileService service;
  private final Preferences preferences;
  private final LocalCache cache;
  private final AppPaths paths;
  private final String vaultDescription;
  private final Executor ui;

  private final ObservableList<Profile> profiles = FXCollections.observableArrayList();
  private final ObjectProperty<Profile> editing = new SimpleObjectProperty<>();
  private final LongProperty activeId = new SimpleLongProperty(Profile.NEW);
  private final StringProperty name = new SimpleStringProperty("");
  private final StringProperty engineUrl = new SimpleStringProperty("");
  private final StringProperty engineToken = new SimpleStringProperty("");
  private final StringProperty airflowUrl = new SimpleStringProperty("");
  private final StringProperty airflowUser = new SimpleStringProperty("");
  private final StringProperty airflowPassword = new SimpleStringProperty("");
  private final BooleanProperty remember = new SimpleBooleanProperty(true);
  private final StringProperty formError = new SimpleStringProperty("");
  private final ObjectProperty<Field> invalidField = new SimpleObjectProperty<>();
  private final BooleanProperty busy = new SimpleBooleanProperty(false);
  private final BooleanProperty testing = new SimpleBooleanProperty(false);
  private final ObjectProperty<TestResult> testResult = new SimpleObjectProperty<>();

  /** The form as it was opened or last saved: what {@link #dirty()} compares with. */
  private Form pristine = Form.EMPTY;

  /** The stored secrets of the profile in the form are on their way from the vault. */
  private boolean openingSecrets;

  /** Could not be opened, so the empty field does not mean that the profile has none. */
  private boolean tokenUnreadable;

  private boolean passwordUnreadable;

  private final ObjectProperty<Preferences.Theme> theme;
  private final BooleanProperty reducedMotion;
  private final ObjectProperty<Preferences.Refresh> refresh;
  private final IntegerProperty runTimeout;
  private final StringProperty dataSize = new SimpleStringProperty("—");
  private final ObjectProperty<LocalCache.Counts> cacheCounts = new SimpleObjectProperty<>();
  private final BooleanProperty refreshing = new SimpleBooleanProperty();
  private boolean refreshRequested;
  private final BooleanProperty clearing = new SimpleBooleanProperty();
  private CompletableFuture<Void> pendingClear;

  /** A new connection is being typed in: reloading the list must not replace the form. */
  private boolean creating;

  /** Counts the profiles shown in the form; a test result for an earlier one is dropped. */
  private long formGeneration;

  private long testGeneration;
  private long tokenRevision;
  private long passwordRevision;
  private int pendingOperations;

  public SettingsModel(
      ProfileService service,
      Session session,
      Preferences preferences,
      LocalCache cache,
      AppPaths paths,
      String vaultDescription,
      Executor ui) {
    this.service = service;
    this.preferences = preferences;
    this.cache = cache;
    this.paths = paths;
    this.vaultDescription = vaultDescription;
    this.ui = ui;
    for (StringProperty input :
        List.of(name, engineUrl, engineToken, airflowUrl, airflowPassword)) {
      input.addListener(
          (property, before, value) -> {
            if (invalidField.get() != null) {
              clearError(); // the user is correcting it
            }
          });
    }
    engineUrl.addListener((property, before, value) -> invalidateTestResult());
    engineToken.addListener(
        (property, before, value) -> {
          tokenRevision++;
          invalidateTestResult();
        });
    airflowUrl.addListener((property, before, value) -> invalidateTestResult());
    airflowUser.addListener((property, before, value) -> invalidateTestResult());
    airflowPassword.addListener(
        (property, before, value) -> {
          passwordRevision++;
          invalidateTestResult();
        });
    theme = new SimpleObjectProperty<>(preferences.theme());
    theme.addListener((property, before, value) -> preferences.theme(value));
    reducedMotion = new SimpleBooleanProperty(preferences.reducedMotion());
    reducedMotion.addListener((property, before, value) -> preferences.reducedMotion(value));
    refresh = new SimpleObjectProperty<>(preferences.refresh());
    refresh.addListener((property, before, value) -> preferences.refresh(value));
    runTimeout = new SimpleIntegerProperty(preferences.runTimeoutMinutes());
    runTimeout.addListener(
        (property, before, value) -> preferences.runTimeoutMinutes(value.intValue()));
    // A change made elsewhere (a shortcut, another window) shows here too.
    preferences.subscribe(
        key ->
            ui.execute(
                () -> {
                  theme.set(preferences.theme());
                  reducedMotion.set(preferences.reducedMotion());
                  refresh.set(preferences.refresh());
                  runTimeout.set(preferences.runTimeoutMinutes());
                }));
    session.current().ifPresent(connection -> activeId.set(connection.profile().id()));
    session.subscribe(
        connection ->
            ui.execute(
                () -> activeId.set(connection.map(c -> c.profile().id()).orElse(Profile.NEW))));
  }

  /** Reads the profiles and shows the active one, or the local defaults when there is none. */
  public void load() {
    service
        .list()
        .whenComplete(
            (list, failure) ->
                ui.execute(
                    () -> {
                      if (failure != null) {
                        fail(null, Messages.of("读取连接", failure));
                        return;
                      }
                      profiles.setAll(list);
                      if (creating) {
                        return;
                      }
                      Optional<Profile> active =
                          list.stream().filter(p -> p.id() == activeId.get()).findFirst();
                      if (editing.get() == null || !list.contains(editing.get())) {
                        active
                            .or(() -> list.stream().findFirst())
                            .ifPresentOrElse(this::edit, this::newProfile);
                      }
                    }));
    refreshLocalData();
  }

  private Form form() {
    return new Form(
        text(name),
        text(engineUrl),
        text(engineToken),
        text(airflowUrl),
        text(airflowUser),
        text(airflowPassword),
        remember.get());
  }

  private static String text(StringProperty property) {
    return property.get() == null ? "" : property.get();
  }

  /** Whether the form holds changes that were not saved. */
  public boolean dirty() {
    return !form().equals(pristine);
  }

  private void fail(Field field, String sentence) {
    invalidField.set(field);
    formError.set(sentence);
  }

  private void clearError() {
    fail(null, "");
  }

  /** Fills the form with a profile; its secrets are opened in the background. */
  public void edit(Profile profile) {
    creating = false;
    formGeneration++;
    editing.set(profile);
    name.set(profile.name());
    engineUrl.set(profile.engineUrl().toString());
    airflowUrl.set(profile.airflowUrl().toString());
    airflowUser.set(profile.airflowUser());
    remember.set(profile.rememberSecrets());
    engineToken.set("");
    airflowPassword.set("");
    clearError();
    testResult.set(null);
    pristine = form();
    openingSecrets = true;
    secretsUnreadable(false, false);
    operationStarted();
    long opened = formGeneration;
    long tokenAtOpen = tokenRevision;
    long passwordAtOpen = passwordRevision;
    service
        .secrets(profile)
        .whenComplete(
            (secrets, failure) ->
                ui.execute(
                    () -> {
                      operationFinished();
                      if (opened != formGeneration) {
                        return;
                      }
                      openingSecrets = false;
                      Profile.Secrets readable = failure == null ? secrets : stillReadable(failure);
                      String token = readable.engineToken().orElse("");
                      String password = readable.airflowPassword().orElse("");
                      pristine = pristine.withSecrets(token, password);
                      if (tokenAtOpen == tokenRevision) {
                        engineToken.set(token);
                      }
                      if (passwordAtOpen == passwordRevision) {
                        airflowPassword.set(password);
                      }
                    }));
  }

  /** Says which stored secrets could not be read and returns the others. */
  private Profile.Secrets stillReadable(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof ProfileRepository.UnreadableSecrets lost) {
        secretsUnreadable(lost.engineToken(), lost.airflowPassword());
        fail(null, tokenUnreadable ? TOKEN_UNREADABLE : PASSWORD_UNREADABLE);
        return lost.readable();
      }
    }
    secretsUnreadable(true, true);
    fail(null, Messages.of("读取口令", failure));
    return Profile.Secrets.NONE;
  }

  private void secretsUnreadable(boolean token, boolean password) {
    tokenUnreadable = token;
    passwordUnreadable = password;
  }

  /** A new profile with the defaults of a local Compose deployment. */
  public void newProfile() {
    Profile defaults = Profile.localDefaults();
    creating = true;
    formGeneration++;
    editing.set(null);
    name.set(profiles.isEmpty() ? defaults.name() : "");
    engineUrl.set(defaults.engineUrl().toString());
    airflowUrl.set(defaults.airflowUrl().toString());
    airflowUser.set(defaults.airflowUser());
    remember.set(true);
    engineToken.set("");
    airflowPassword.set("");
    clearError();
    testResult.set(null);
    openingSecrets = false;
    secretsUnreadable(false, false);
    pristine = form();
  }

  /** The profile the form describes, or empty with {@link #formError} saying what is wrong. */
  Optional<Profile> fromForm() {
    // A field that is still wrong is reported anew, and so gets the focus again.
    clearError();
    long id = editing.get() == null ? Profile.NEW : editing.get().id();
    String profileName = text(name).strip();
    if (openingSecrets) {
      // The empty fields are not the profile's secrets yet; saving them would delete those.
      fail(null, "正在读取保存的口令。");
      return Optional.empty();
    }
    if (profileName.isEmpty()) {
      fail(Field.NAME, "给连接起一个名称。");
      return Optional.empty();
    }
    if (profiles.stream().anyMatch(p -> p.id() != id && p.name().equals(profileName))) {
      fail(Field.NAME, "已有同名连接，换一个名称。");
      return Optional.empty();
    }
    Optional<URI> engine = url(engineUrl.get(), Field.ENGINE_URL, "引擎地址");
    if (engine.isEmpty()) {
      return Optional.empty();
    }
    if (!HttpTransport.headerSafe(text(engineToken).strip())) {
      fail(Field.ENGINE_TOKEN, "引擎令牌含有无法发送的字符。重新粘贴。");
      return Optional.empty();
    }
    Optional<URI> airflow = url(airflowUrl.get(), Field.AIRFLOW_URL, "Airflow 地址");
    if (airflow.isEmpty()) {
      return Optional.empty();
    }
    if (tokenUnreadable && text(engineToken).isBlank()) {
      fail(Field.ENGINE_TOKEN, TOKEN_UNREADABLE);
      return Optional.empty();
    }
    if (passwordUnreadable && text(airflowPassword).isEmpty()) {
      fail(Field.AIRFLOW_PASSWORD, PASSWORD_UNREADABLE);
      return Optional.empty();
    }
    clearError();
    return Optional.of(
        new Profile(
            id, profileName, engine.get(), airflow.get(), text(airflowUser), remember.get()));
  }

  private Optional<URI> url(String text, Field field, String label) {
    String value = text == null ? "" : text.strip();
    String start = value.toLowerCase(Locale.ROOT);
    String reason =
        start.startsWith("http://") || start.startsWith("https://")
            ? "的主机名或格式不正确。"
            : "要以 http:// 或 https:// 开头。";
    try {
      URI uri = new URI(value);
      String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
      if ((scheme.equals("http") || scheme.equals("https")) && uri.getHost() != null) {
        if (uri.getRawUserInfo() != null) {
          // The address is stored and shown as plain text; the secrets have their own fields.
          reason = "不能带用户名或口令。";
        } else if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
          reason = "不能带 ? 或 # 部分。";
        } else {
          return Optional.of(uri);
        }
      }
    } catch (URISyntaxException malformed) {
      // reported below
    }
    fail(field, label + reason);
    return Optional.empty();
  }

  private Profile.Secrets secrets() {
    return new Profile.Secrets(
        Optional.ofNullable(engineToken.get()).map(String::strip),
        Optional.ofNullable(airflowPassword.get()));
  }

  public CompletableFuture<Profile> save() {
    return save(false);
  }

  private CompletableFuture<Profile> save(boolean activate) {
    Optional<Profile> profile = fromForm();
    if (profile.isEmpty()) {
      return CompletableFuture.failedFuture(new Declined(formError.get()));
    }
    operationStarted();
    long savedForm = formGeneration;
    Form submitted = form();
    CompletableFuture<Profile> saving =
        activate
            ? service.saveAndActivate(profile.get(), secrets())
            : service.save(profile.get(), secrets());
    return saving.whenComplete(
        (saved, failure) ->
            ui.execute(
                () -> {
                  operationFinished();
                  if (savedForm != formGeneration) {
                    service.list().thenAccept(list -> ui.execute(() -> profiles.setAll(list)));
                    return;
                  }
                  if (failure != null) {
                    fail(null, Messages.of("保存连接", failure));
                    return;
                  }
                  creating = false;
                  pristine = submitted;
                  secretsUnreadable(false, false);
                  editing.set(saved);
                  service.list().thenAccept(list -> ui.execute(() -> profiles.setAll(list)));
                }));
  }

  public CompletableFuture<Void> delete() {
    Profile profile = editing.get();
    if (profile == null) {
      newProfile();
      return CompletableFuture.completedFuture(null);
    }
    long deletedForm = formGeneration;
    operationStarted();
    return service
        .delete(profile)
        .whenComplete(
            (ignored, failure) ->
                ui.execute(
                    () -> {
                      operationFinished();
                      if (deletedForm == formGeneration) {
                        if (failure != null) {
                          fail(null, Messages.of("删除连接", failure));
                        } else {
                          editing.set(null);
                          load();
                        }
                      } else if (failure == null) {
                        service.list().thenAccept(list -> ui.execute(() -> profiles.setAll(list)));
                      }
                    }));
  }

  public CompletableFuture<TestResult> test() {
    Optional<Profile> profile = fromForm();
    if (profile.isEmpty()) {
      return CompletableFuture.failedFuture(new Declined(formError.get()));
    }
    operationStarted();
    testing.set(true);
    invalidateTestResult();
    long testedForm = formGeneration;
    long testedGeneration = testGeneration;
    return service
        .test(profile.get(), secrets())
        .whenComplete(
            (result, failure) ->
                ui.execute(
                    () -> {
                      operationFinished();
                      testing.set(false);
                      if (testedForm == formGeneration && testedGeneration == testGeneration) {
                        testResult.set(result);
                      }
                    }));
  }

  /**
   * Connects with what the form says: the form is saved first, so edits that were not saved yet (a
   * pasted token, a new address) are the ones the connection uses.
   */
  public CompletableFuture<Void> activate() {
    return save(true).thenApply(saved -> null);
  }

  private void invalidateTestResult() {
    testGeneration++;
    testResult.set(null);
  }

  private void operationStarted() {
    pendingOperations++;
    busy.set(true);
  }

  private void operationFinished() {
    pendingOperations--;
    busy.set(pendingOperations != 0);
  }

  /** Deletes the cached runs and the activity record; settings and profiles stay. */
  public CompletableFuture<Void> clearCache() {
    if (pendingClear != null) {
      return pendingClear;
    }
    var request = cache.clear();
    pendingClear = request;
    clearing.set(true);
    request.whenCompleteAsync(
        (ignored, failure) -> {
          pendingClear = null;
          boolean readPending = refreshing.get();
          refreshing.set(true);
          clearing.set(false);
          if (readPending) {
            refreshRequested = true;
          } else {
            readLocalData();
          }
        },
        ui);
    return request;
  }

  public void refreshLocalData() {
    if (clearing.get()) {
      return; // Clear completion always requests a fresh sample.
    }
    if (refreshing.get()) {
      refreshRequested = true;
      return;
    }
    refreshing.set(true);
    readLocalData();
  }

  /** One read in flight and one trailing request. An obsolete result never reaches the view. */
  private void readLocalData() {
    refreshRequested = false;
    var counts = cache.counts().exceptionally(failure -> null);
    var bytes =
        CompletableFuture.supplyAsync(paths::managedBytes, Thread::startVirtualThread)
            .exceptionally(failure -> -1L);
    counts.thenAcceptBothAsync(
        bytes,
        (sample, size) -> {
          if (clearing.get()) {
            refreshing.set(false);
          } else if (refreshRequested) {
            readLocalData();
          } else {
            cacheCounts.set(sample);
            dataSize.set(size < 0 ? "—" : Formats.bytes(size));
            refreshing.set(false);
          }
        },
        ui);
  }

  public ObservableList<Profile> profiles() {
    return profiles;
  }

  public ReadOnlyObjectProperty<Profile> editing() {
    return editing;
  }

  public ReadOnlyLongProperty activeId() {
    return activeId;
  }

  public StringProperty name() {
    return name;
  }

  public StringProperty engineUrl() {
    return engineUrl;
  }

  public StringProperty engineToken() {
    return engineToken;
  }

  public StringProperty airflowUrl() {
    return airflowUrl;
  }

  public StringProperty airflowUser() {
    return airflowUser;
  }

  public StringProperty airflowPassword() {
    return airflowPassword;
  }

  public BooleanProperty remember() {
    return remember;
  }

  public ReadOnlyStringProperty formError() {
    return formError;
  }

  /** The field {@link #formError()} is about; null when it is about none in particular. */
  public ReadOnlyObjectProperty<Field> invalidField() {
    return invalidField;
  }

  /** A connection test is on its way. */
  public ReadOnlyBooleanProperty testing() {
    return testing;
  }

  public ReadOnlyBooleanProperty busy() {
    return busy;
  }

  public ReadOnlyObjectProperty<TestResult> testResult() {
    return testResult;
  }

  public ObjectProperty<Preferences.Theme> theme() {
    return theme;
  }

  public BooleanProperty reducedMotion() {
    return reducedMotion;
  }

  public ObjectProperty<Preferences.Refresh> refresh() {
    return refresh;
  }

  public IntegerProperty runTimeout() {
    return runTimeout;
  }

  public ReadOnlyStringProperty dataSize() {
    return dataSize;
  }

  public ReadOnlyObjectProperty<LocalCache.Counts> cacheCounts() {
    return cacheCounts;
  }

  public ReadOnlyBooleanProperty refreshing() {
    return refreshing;
  }

  public ReadOnlyBooleanProperty clearing() {
    return clearing;
  }

  public Path dataLocation() {
    return paths.home();
  }

  public String vaultDescription() {
    return vaultDescription;
  }
}
