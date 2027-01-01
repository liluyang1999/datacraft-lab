package com.example.datacraft.desktop.ui.shell;

import com.example.datacraft.desktop.ui.component.Controls;
import com.example.datacraft.desktop.ui.component.Icons;
import com.example.datacraft.desktop.ui.component.Page;
import javafx.scene.layout.HBox;

/**
 * The one bar of the window: the views on the left, the connection and refresh on the right. It
 * keeps to the column of the pages below it, so both edges line up on a wide screen.
 */
final class TopBar extends HBox {

  TopBar(ViewTabs tabs, ConnectionSwitch connection, Runnable refresh) {
    getStyleClass().add("top-bar");
    setMaxWidth(Page.MAX_WIDTH);
    getChildren()
        .addAll(
            tabs,
            Controls.grow(),
            connection,
            Controls.flush(Controls.iconButton(Icons.refresh(), "刷新（Ctrl+R）", refresh)));
  }
}
