package com.example.datacraft.desktop.ui.shell;

import com.example.datacraft.desktop.service.BackendStatus;
import com.example.datacraft.desktop.service.BackendStatus.State;
import com.example.datacraft.desktop.service.Messages;
import com.example.datacraft.desktop.service.ProfileService;
import com.example.datacraft.desktop.service.Session;
import com.example.datacraft.desktop.store.Profile;
import com.example.datacraft.desktop.ui.component.Controls;
import com.example.datacraft.desktop.ui.component.Icons;
import com.example.datacraft.desktop.ui.component.StatusRing;
import com.example.datacraft.desktop.ui.component.Tones;
import com.example.datacraft.desktop.util.Formats;
import com.example.datacraft.desktop.viewmodel.Labels;
import com.example.datacraft.desktop.viewmodel.StatusModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;

/**
 * Which connection the app works on, and how its two backends do: one ring each, a word only when
 * something is wrong, everything else in the hover text. The menu changes the connection.
 */
public final class ConnectionSwitch extends MenuButton {

  static final String NONE = "未连接";
  private static final double MAX_WIDTH = 300;

  private final ProfileService profiles;
  private final Executor ui;
  private final Runnable manage;
  private final Runnable refresh;
  private final Consumer<String> failure;
  private final StatusModel status;
  private final StatusRing engine = StatusRing.dot();
  private final StatusRing airflow = StatusRing.dot();
  private final Label trouble = Controls.label("");
  private final Tooltip tooltip = Controls.tip("");
  private long activeProfile = Profile.NEW;

  public ConnectionSwitch(
      ProfileService profiles,
      Session session,
      StatusModel status,
      Executor ui,
      Runnable manage,
      Runnable refresh,
      Consumer<String> failure) {
    this.profiles = profiles;
    this.status = status;
    this.ui = ui;
    this.manage = manage;
    this.refresh = refresh;
    this.failure = failure;
    getStyleClass().addAll("quiet", "connection-switch");
    setMnemonicParsing(false); // the name of a connection may hold underscores
    setMaxWidth(MAX_WIDTH);
    HBox marks = Controls.row(6, engine, airflow, trouble);
    marks.setMouseTransparent(true);
    trouble.setMinWidth(USE_PREF_SIZE);
    trouble.managedProperty().bind(trouble.visibleProperty());
    setGraphic(marks);
    setTooltip(tooltip);
    // A menu without items does not open, so it always holds the way to the settings; the
    // connections are read ahead and again whenever it opens.
    fill(List.of());
    setOnShowing(event -> load());
    status.engine().addListener((property, before, now) -> describe());
    status.airflow().addListener((property, before, now) -> describe());
    connected(session.profile());
    session.subscribe(connection -> changed(session));
    session.subscribeLabel(profile -> changed(session));
    load();
  }

  private void changed(Session session) {
    ui.execute(
        () -> {
          connected(session.profile());
          load();
        });
  }

  private void connected(Optional<Profile> profile) {
    setText(profile.map(Profile::name).orElse(NONE));
    activeProfile = profile.map(Profile::id).orElse(Profile.NEW);
    describe();
  }

  private void describe() {
    BackendStatus first = status.engine().get();
    BackendStatus second = status.airflow().get();
    engine.set(Tones.of(first), "引擎 " + Labels.status(first));
    airflow.set(Tones.of(second), "Airflow " + Labels.status(second));
    String words = trouble(first, second);
    trouble.setText(words);
    trouble.setVisible(!words.isEmpty());
    boolean degradedOnly =
        first.state() != State.DOWN
            && first.state() != State.UNAUTHORIZED
            && second.state() != State.DOWN
            && second.state() != State.UNAUTHORIZED;
    Controls.styled(trouble, "text-warning", degradedOnly);
    Controls.styled(trouble, "text-failed", !degradedOnly);
    tooltip.setText(getText() + "\n" + line("引擎", first) + "\n" + line("Airflow", second));
    setAccessibleText(
        getText() + "，引擎 " + Labels.status(first) + "，Airflow " + Labels.status(second));
  }

  /** What is wrong in a word or two; empty while nothing asks for the user. */
  public static String trouble(BackendStatus engine, BackendStatus airflow) {
    boolean first = wrong(engine);
    boolean second = wrong(airflow);
    if (first && second) {
      return engine.state() == airflow.state() ? "均" + Labels.status(engine) : "均异常";
    }
    if (first) {
      return "引擎" + Labels.status(engine);
    }
    return second ? "Airflow " + Labels.status(airflow) : "";
  }

  private static boolean wrong(BackendStatus status) {
    return switch (status.state()) {
      case DEGRADED, UNAUTHORIZED, DOWN -> true;
      case CONNECTING, UP, NOT_CONFIGURED -> false;
    };
  }

  private static String line(String name, BackendStatus status) {
    if (status.state() == State.UP) {
      return name
          + "："
          + Labels.status(status)
          + status.latency().map(latency -> "，" + Formats.latency(latency)).orElse("");
    }
    return name + "：" + (wrong(status) ? status.summary() : Labels.status(status));
  }

  private void load() {
    profiles
        .list()
        .whenComplete(
            (list, problem) ->
                ui.execute(
                    () -> {
                      if (problem == null) {
                        fill(list);
                      } else {
                        failure.accept(Messages.of("读取连接", problem));
                      }
                    }));
  }

  private void fill(List<Profile> list) {
    List<MenuItem> items = new ArrayList<>();
    for (Profile each : list) {
      MenuItem choose = Controls.menuItem(Formats.preview(each.name(), 32), () -> activate(each));
      if (each.id() == activeProfile) {
        choose.setGraphic(Icons.of(Icons.Glyph.CHECK, 16));
      }
      items.add(choose);
    }
    if (!list.isEmpty()) {
      items.add(new SeparatorMenuItem());
    }
    items.add(Controls.menuItem("管理连接", manage));
    getItems().setAll(items);
  }

  /** Choosing the active connection again keeps it, with every draft, and asks it once more. */
  private void activate(Profile profile) {
    if (profile.id() == activeProfile) {
      refresh.run();
      return;
    }
    profiles
        .activate(profile)
        .exceptionally(
            problem -> {
              ui.execute(() -> failure.accept(Messages.of("切换连接", problem)));
              return null;
            });
  }
}
