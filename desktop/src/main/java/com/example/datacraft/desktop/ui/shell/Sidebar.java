package com.example.datacraft.desktop.ui.shell;

import com.example.datacraft.desktop.app.BuildInfo;
import com.example.datacraft.desktop.service.Messages;
import com.example.datacraft.desktop.service.ProfileService;
import com.example.datacraft.desktop.service.Session;
import com.example.datacraft.desktop.store.Profile;
import com.example.datacraft.desktop.ui.component.Controls;
import com.example.datacraft.desktop.ui.component.Icons;
import com.example.datacraft.desktop.ui.shell.Navigator.Destination;
import com.example.datacraft.desktop.util.Formats;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import javafx.geometry.Insets;
import javafx.scene.CacheHint;
import javafx.scene.Node;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

/**
 * The cyanotype plate on the left: the logomark with the name and version, the five main views,
 * then settings and the active connection. It can fold to 64 px, keeping only the icons.
 */
public final class Sidebar extends VBox {

  static final double WIDTH = 208;
  static final double COLLAPSED = 64;

  private final Map<Destination, ToggleButton> items = new EnumMap<>(Destination.class);
  private final Map<Destination, Label> badges = new EnumMap<>(Destination.class);
  private final ToggleGroup group = new ToggleGroup();
  private final Label name = Controls.label(BuildInfo.PRODUCT, "wordmark-name");
  private final Label latin = Controls.label("v" + BuildInfo.version(), "wordmark-latin");
  private final VBox wordmarkText = new VBox(name, latin);
  private final MenuButton profile = new MenuButton("未连接");
  private long activeProfile = Profile.NEW;
  private boolean collapsed;

  public Sidebar(
      Consumer<Destination> navigate,
      ProfileService profiles,
      Session session,
      Executor ui,
      Consumer<String> failure) {
    getStyleClass().add("sidebar");
    wordmarkText.getStyleClass().add("wordmark-text");
    HBox wordmark = new HBox(new BrandMark(), wordmarkText);
    wordmark.getStyleClass().add("wordmark");
    wordmark.setAccessibleText(BuildInfo.PRODUCT + " " + BuildInfo.version());
    getChildren().add(wordmark);
    for (Destination destination : Destination.values()) {
      if (destination == Destination.SETTINGS) {
        continue;
      }
      getChildren().add(item(destination, navigate));
    }
    getChildren().add(Controls.grow());
    Node divider = Controls.rule();
    divider.getStyleClass().setAll("sidebar-divider");
    VBox.setMargin(divider, new Insets(8, 16, 8, 16));
    getChildren().addAll(divider, item(Destination.SETTINGS, navigate));

    profile.getStyleClass().add("profile-switch");
    profile.setMaxWidth(Double.MAX_VALUE);
    profile.setTooltip(new Tooltip("切换连接"));
    VBox.setMargin(profile, new Insets(8, 16, 0, 16));
    // A menu without items does not open, so it always holds the way to the settings; the
    // connections are read ahead and again whenever it opens.
    fillProfiles(List.of(), profiles, ui, navigate, failure);
    Runnable reload = () -> loadProfiles(profiles, ui, navigate, failure);
    profile.setOnShowing(event -> reload.run());
    getChildren().add(profile);
    connected(session.current());
    session.subscribe(
        connection ->
            ui.execute(
                () -> {
                  connected(connection);
                  reload.run();
                }));
    reload.run();

    group
        .selectedToggleProperty()
        .addListener(
            (property, before, selected) -> {
              if (selected == null && before != null) {
                before.setSelected(true); // the current view stays marked
              }
            });
    setMinWidth(WIDTH);
    setPrefWidth(WIDTH);
    setMaxWidth(WIDTH);
    // The plate never changes between frames: draw it once and reuse the bitmap.
    setCache(true);
    setCacheHint(CacheHint.SPEED);
  }

  private ToggleButton item(Destination destination, Consumer<Destination> navigate) {
    ToggleButton item = new ToggleButton(destination.title());
    item.getStyleClass().setAll("nav-item");
    item.setGraphic(icon(destination));
    item.setToggleGroup(group);
    item.setMaxWidth(Double.MAX_VALUE);
    item.setAccessibleText(destination.title());
    item.setOnAction(event -> navigate.accept(destination));
    // The pill is flush with the plate's left edge and stops short of its right one.
    VBox.setMargin(item, new Insets(0, 12, 0, 0));
    items.put(destination, item);
    return item;
  }

  private static Node icon(Destination destination) {
    return switch (destination) {
      case OVERVIEW -> Icons.overview();
      case JOBS -> Icons.jobs();
      case PIPELINES -> Icons.pipelines();
      case MONITOR -> Icons.of(Icons.Glyph.GAUGE);
      case ACTIVITY -> Icons.activity();
      case SETTINGS -> Icons.settings();
    };
  }

  private void connected(Optional<Session.Connection> connection) {
    profile.setText(connection.map(c -> c.profile().name()).orElse("未连接"));
    activeProfile = connection.map(c -> c.profile().id()).orElse(Profile.NEW);
  }

  private void loadProfiles(
      ProfileService profiles,
      Executor ui,
      Consumer<Destination> navigate,
      Consumer<String> failure) {
    profiles
        .list()
        .whenComplete(
            (list, problem) ->
                ui.execute(
                    () -> {
                      if (problem == null) {
                        fillProfiles(list, profiles, ui, navigate, failure);
                      } else {
                        failure.accept(Messages.of("读取连接", problem));
                      }
                    }));
  }

  private void fillProfiles(
      List<Profile> list,
      ProfileService profiles,
      Executor ui,
      Consumer<Destination> navigate,
      Consumer<String> failure) {
    List<MenuItem> items = new ArrayList<>();
    for (Profile each : list) {
      MenuItem choose = new MenuItem(Formats.preview(each.name(), 32));
      if (each.id() == activeProfile) {
        choose.setGraphic(Icons.of(Icons.Glyph.CHECK, 16));
      }
      choose.setOnAction(
          event ->
              profiles
                  .activate(each)
                  .exceptionally(
                      problem -> {
                        ui.execute(() -> failure.accept(Messages.of("切换连接", problem)));
                        return null;
                      }));
      items.add(choose);
    }
    if (!list.isEmpty()) {
      items.add(new SeparatorMenuItem());
    }
    MenuItem manage = new MenuItem("管理连接");
    manage.setOnAction(event -> navigate.accept(Destination.SETTINGS));
    items.add(manage);
    profile.getItems().setAll(items);
  }

  /**
   * Shows {@code count} as a small pill on the item, hidden while it is zero: how many alerts the
   * monitor has. The count is also part of the item's accessible text.
   */
  public void badge(Destination destination, javafx.beans.value.ObservableIntegerValue count) {
    ToggleButton item = items.get(destination);
    Label pill = Controls.label("", "nav-badge", "latin");
    pill.setMouseTransparent(true);
    Runnable show =
        () -> {
          int value = count.get();
          pill.setText(value > 99 ? "99+" : Integer.toString(value));
          pill.setVisible(value > 0);
          item.setAccessibleText(destination.title() + (value > 0 ? "，" + value + " 项需要关注" : ""));
        };
    count.addListener((property, before, now) -> show.run());
    badges.put(destination, pill);
    // The pill floats at the item's right edge, over the label's free space.
    javafx.scene.layout.StackPane.setAlignment(pill, javafx.geometry.Pos.CENTER_RIGHT);
    show.run();
    if (item.getParent() == this) {
      // Put the holder in the item's place first: adding the item to it takes it out of this
      // box, which would shift every later item by one.
      int index = getChildren().indexOf(item);
      javafx.scene.layout.StackPane holder = new javafx.scene.layout.StackPane();
      holder.getStyleClass().add("nav-holder");
      holder.setMaxWidth(Double.MAX_VALUE);
      VBox.setMargin(holder, VBox.getMargin(item));
      VBox.setMargin(item, null);
      getChildren().set(index, holder);
      holder.getChildren().addAll(item, pill);
    }
  }

  /** Marks the current view. */
  public void select(Destination destination) {
    ToggleButton item = items.get(destination);
    if (item != null && !item.isSelected()) {
      item.setSelected(true);
    }
  }

  public void collapsed(boolean fold) {
    collapsed = fold;
    double width = fold ? COLLAPSED : WIDTH;
    setMinWidth(width);
    setPrefWidth(width);
    setMaxWidth(width);
    if (fold) {
      getStyleClass().add("collapsed");
    } else {
      getStyleClass().remove("collapsed");
    }
    wordmarkText.setVisible(!fold);
    wordmarkText.setManaged(!fold);
    badges.values().forEach(pill -> pill.getStyleClass().removeAll("folded"));
    if (fold) {
      badges.values().forEach(pill -> pill.getStyleClass().add("folded"));
    }
    profile.setVisible(!fold);
    profile.setManaged(!fold);
    items
        .values()
        .forEach(
            item -> {
              item.setContentDisplay(fold ? ContentDisplay.GRAPHIC_ONLY : ContentDisplay.LEFT);
              item.setTooltip(fold ? new Tooltip(item.getText()) : null);
            });
  }

  public boolean collapsed() {
    return collapsed;
  }
}
