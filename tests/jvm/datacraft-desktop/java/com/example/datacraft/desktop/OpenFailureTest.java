package com.example.datacraft.desktop;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.app.AppPaths;
import com.example.datacraft.desktop.store.LocalStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What the app says when its own data cannot be opened. */
class OpenFailureTest {

  @TempDir Path home;

  private String text(Path file) {
    try {
      LocalStore.open(file).close();
    } catch (IllegalStateException failure) {
      return DesktopApp.openFailureText(failure, home);
    }
    throw new AssertionError("the store was opened");
  }

  @Test
  void dataOfANewerVersionIsNotToBeMovedAway() throws Exception {
    Path file = new AppPaths(home).ensureCreated().database();
    try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
        var statement = connection.createStatement()) {
      statement.execute("PRAGMA user_version=" + (LocalStore.SCHEMA_VERSION + 1));
    }
    String text = text(file);
    assertTrue(text.contains("安装新版"), text);
    assertFalse(text.contains("移到"), text);
  }

  @Test
  void aFolderThatCannotBeCreatedIsExplainedToo() throws Exception {
    Path blocked = Files.writeString(home.resolve("file"), "in the way").resolve("home");
    var failure =
        assertThrows(
            java.io.UncheckedIOException.class, () -> new AppPaths(blocked).ensureCreated());
    String text = DesktopApp.openFailureText(failure, blocked);
    assertTrue(text.contains("无法写入"), text);
    assertTrue(text.contains(blocked.toString()), text);
    assertFalse(text.contains("Cannot create"), text);
  }

  @Test
  void aDamagedFileIsExplainedWithoutTechnicalText() throws Exception {
    Path file = home.resolve("datacraft.db");
    Files.writeString(file, "this is not a database, only a file of the same name");
    String text = text(file);
    assertTrue(text.contains("关闭其他正在运行的数艺工坊"), text);
    assertTrue(text.contains(home.toString()), text);
    assertFalse(text.contains("Cannot open"), text);
  }
}
