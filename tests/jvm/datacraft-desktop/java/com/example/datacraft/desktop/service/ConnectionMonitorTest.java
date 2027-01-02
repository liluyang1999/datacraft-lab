package com.example.datacraft.desktop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.api.HttpTransport;
import com.example.datacraft.desktop.api.StubServer;
import com.example.datacraft.desktop.app.AppPaths;
import com.example.datacraft.desktop.service.BackendStatus.State;
import com.example.datacraft.desktop.service.ConnectionMonitor.Snapshot;
import com.example.datacraft.desktop.store.ActivityRepository;
import com.example.datacraft.desktop.store.ActivityRepository.Entry;
import com.example.datacraft.desktop.store.LocalStore;
import com.example.datacraft.desktop.store.Profile;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConnectionMonitorTest {

  private static final Duration INTERVAL = Duration.ofSeconds(5);

  @TempDir Path home;
  private final FakeBackends backends = new FakeBackends();
  private final HttpTransport transport = new HttpTransport();
  private final ManualTicker ticker = new ManualTicker();
  private final BlockingQueue<Snapshot> snapshots = new LinkedBlockingQueue<>();
  private LocalStore store;
  private ActivityLog activity;
  private Session session;
  private ConnectionMonitor monitor;

  @BeforeEach
  void open() {
    store = LocalStore.open(new AppPaths(home).ensureCreated().database());
    activity = new ActivityLog(new ActivityRepository(store), Clock.systemUTC());
    session = new Session(transport, Clock.systemUTC());
    monitor = new ConnectionMonitor(session, ticker, Clock.systemUTC(), activity, () -> INTERVAL);
    monitor.subscribe(snapshots::add);
  }

  @AfterEach
  void close() {
    monitor.pause();
    transport.close();
    backends.close();
    store.close();
  }

  private void connect(URI engine, String token, URI airflow, String password) {
    Profile profile = new Profile(1, "测试", engine, airflow, "admin", false);
    session.activate(
        profile, new Profile.Secrets(Optional.ofNullable(token), Optional.ofNullable(password)));
    ticker.advance(Duration.ZERO);
  }

  private Snapshot await(Predicate<Snapshot> condition) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (System.nanoTime() < deadline) {
      Snapshot snapshot = snapshots.poll(100, TimeUnit.MILLISECONDS);
      if (snapshot != null && condition.test(snapshot)) {
        return snapshot;
      }
    }
    throw new AssertionError("no snapshot matched; the last is " + monitor.snapshot());
  }

  private List<String> activityTexts() {
    return activity.recent(50).join().stream().map(Entry::text).toList();
  }

  @Test
  void switchingProfilesWhilePausedClearsHistoryWithoutStartingNetworkChecks()
      throws InterruptedException {
    connect(backends.engine.uri(), FakeBackends.TOKEN, backends.airflow.uri(), "pw");
    await(s -> s.engine().state() == State.UP && s.airflow().state() == State.UP);
    monitor.pause();
    session.clear();
    assertTrue(ticker.pending().isEmpty());
    assertTrue(monitor.snapshot().engineSamples().isEmpty());
    assertTrue(monitor.snapshot().airflowSamples().isEmpty());
    monitor.start();
    ticker.advance(Duration.ZERO);
    await(
        s ->
            s.engine().state() == State.NOT_CONFIGURED
                && s.airflow().state() == State.NOT_CONFIGURED);
  }

  @Test
  void bothBackendsUpWithWorkingCredentials() throws InterruptedException {
    connect(backends.engine.uri(), FakeBackends.TOKEN, backends.airflow.uri(), "pw");
    Snapshot up = await(s -> s.engine().state() == State.UP && s.airflow().state() == State.UP);
    assertEquals("作业 2 个", up.engine().summary());
    assertTrue(up.airflow().summary().startsWith("心跳 "), up.airflow().summary());
    assertTrue(up.engine().latency().isPresent());
    assertEquals(1, up.engineLatency().size());
    assertTrue(activityTexts().contains("引擎 API 已连接"));
    assertTrue(activityTexts().contains("Airflow 已连接"));
  }

  @Test
  void anotherConnectionDoesNotInheritTheBackOffOfTheOneBefore() throws InterruptedException {
    connect(backends.engine.uri(), "w".repeat(40), backends.airflow.uri(), "wrong");
    for (int failure = 1; failure <= 3; failure++) {
      await(s -> s.engine().state() == State.UNAUTHORIZED);
      Duration delay = Poller.backoff(INTERVAL, failure);
      awaitPending(delay);
      ticker.advance(delay);
    }
    awaitPending(Poller.backoff(INTERVAL, 4));
    // The next connection fails as well: its first retry comes after one interval, not after 30 s.
    connect(backends.engine.uri(), "x".repeat(40), backends.airflow.uri(), "wrong");
    awaitPending(INTERVAL);
  }

  /** Waits until both backends have their next check scheduled after {@code delay}. */
  private void awaitPending(Duration delay) throws InterruptedException {
    List<Duration> expected = List.of(delay, delay);
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (!expected.equals(ticker.pending()) && System.nanoTime() < deadline) {
      Thread.sleep(5);
    }
    assertEquals(expected, ticker.pending());
  }

  @Test
  void aWrongTokenShowsAsUnauthorizedNotAsUp() throws InterruptedException {
    connect(backends.engine.uri(), "w".repeat(40), backends.airflow.uri(), "wrong");
    Snapshot snapshot =
        await(
            s ->
                s.engine().state() == State.UNAUTHORIZED
                    && s.airflow().state() == State.UNAUTHORIZED);
    assertEquals("引擎令牌不正确或缺失：在设置里更新令牌。", snapshot.engine().summary());
    assertEquals("Airflow 用户名或口令不正确：在设置里检查连接。", snapshot.airflow().summary());
    assertTrue(activityTexts().contains("引擎 API 认证失败"));
  }

  @Test
  void theHeartbeatWarningUsesTheSameSampleInstantAndAnInclusiveTolerance() {
    var sample = Instant.parse("2026-12-14T00:00:00Z");
    for (long seconds : List.of(-300L, 0L, 300L)) {
      assertTrue(
          ConnectionMonitor.heartbeatWarning(Optional.of(sample.plusSeconds(seconds)), sample)
              .isEmpty());
    }
    assertEquals(
        "心跳过期", ConnectionMonitor.heartbeatWarning(Optional.of(sample.minusSeconds(301)), sample));
    assertEquals(
        "心跳超前", ConnectionMonitor.heartbeatWarning(Optional.of(sample.plusSeconds(301)), sample));
    assertEquals("心跳未知", ConnectionMonitor.heartbeatWarning(Optional.empty(), sample));
  }

  @Test
  void oldHeartbeatsDoNotPassAsAnAllClearEvenWhenTheServerReportsHealthy() throws Exception {
    backends.airflow.on(
        "GET /api/v2/monitor/health",
        200,
        """
        {"metadatabase":{"status":"healthy"},
         "scheduler":{"status":"healthy","latest_scheduler_heartbeat":"2001-01-01T00:00:00Z"},
         "triggerer":{"status":"healthy","latest_triggerer_heartbeat":null}}
        """);
    connect(
        backends.engine.uri(), FakeBackends.TOKEN, backends.airflow.uri(), FakeBackends.PASSWORD);
    var snapshot = await(s -> s.airflowHealth().isPresent());
    assertEquals(State.DEGRADED, snapshot.airflow().state());
    assertTrue(snapshot.airflow().usable());
    assertTrue(snapshot.airflowHealth().orElseThrow().healthy());
    assertEquals("调度器心跳过期、触发器心跳未知", snapshot.airflow().summary());
    backends.healthyAirflow();
    ticker.advance(INTERVAL);
    await(s -> s.airflow().state() == State.UP);
  }

  @Test
  void anUnhealthySchedulerIsDegraded() throws InterruptedException {
    backends.schedulerDown();
    connect(backends.engine.uri(), FakeBackends.TOKEN, backends.airflow.uri(), "pw");
    Snapshot snapshot = await(s -> s.airflow().state() == State.DEGRADED);
    assertEquals("调度器异常", snapshot.airflow().summary());
  }

  @Test
  void anUnreachableEngineIsDownBacksOffAndRecovers() throws InterruptedException {
    StubServer gone = new StubServer();
    URI closed = gone.uri();
    gone.close();
    Profile profile = new Profile(1, "测试", closed, backends.airflow.uri(), "admin", false);
    session.activate(
        profile, new Profile.Secrets(Optional.of(FakeBackends.TOKEN), Optional.of("pw")));
    ticker.advance(Duration.ZERO);
    // Either endpoint may answer first. The same publication can complete both checks.
    Snapshot down = await(s -> s.engine().state() == State.DOWN && s.airflow().state() == State.UP);
    assertTrue(
        down.engine().summary().startsWith("无法连接引擎 API（127.0.0.1:"), down.engine().summary());
    // Refused or timed out, depending on the platform's loopback behaviour.
    assertTrue(down.engine().summary().endsWith("）。确认服务已启动，或在设置里检查地址。"));
    assertTrue(ticker.pending().contains(INTERVAL), "first retry after the base interval");

    ticker.advance(INTERVAL);
    await(s -> s.engine().state() == State.DOWN && s.engine() != down.engine());
    assertTrue(ticker.pending().contains(INTERVAL.multipliedBy(2)), "then twice the interval");
    assertTrue(activityTexts().contains("引擎 API 不可达"));

    session.activate(
        new Profile(1, "测试", backends.engine.uri(), backends.airflow.uri(), "admin", false),
        new Profile.Secrets(Optional.of(FakeBackends.TOKEN), Optional.of("pw")));
    ticker.advance(Duration.ZERO);
    await(s -> s.engine().state() == State.UP);
  }

  @Test
  void aCheckOfThePreviousProfileCannotVouchForTheNextOne() throws Exception {
    java.util.concurrent.CountDownLatch arrived = new java.util.concurrent.CountDownLatch(1);
    java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
    java.util.concurrent.CountDownLatch answered = new java.util.concurrent.CountDownLatch(1);
    backends.engine.on(
        "GET /jobs",
        request -> {
          if (!("Bearer " + FakeBackends.TOKEN).equals(request.header("Authorization"))) {
            return StubServer.Answer.json(401, "{\"error\":\"unauthorized\"}");
          }
          arrived.countDown();
          try {
            release.await(60, TimeUnit.SECONDS);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
          answered.countDown();
          return StubServer.Answer.json(200, "{\"jobs\":[]}");
        });
    // Profile A, with the right token: its first check waits inside GET /jobs.
    connect(backends.engine.uri(), FakeBackends.TOKEN, backends.airflow.uri(), "pw");
    assertTrue(arrived.await(30, TimeUnit.SECONDS));
    // Profile B, with a wrong token, becomes active while A's check is still out.
    session.activate(
        new Profile(2, "B", backends.engine.uri(), backends.airflow.uri(), "admin", false),
        new Profile.Secrets(Optional.of("w".repeat(40)), Optional.of("pw")));
    release.countDown();
    assertTrue(answered.await(30, TimeUnit.SECONDS));
    ticker.advance(Duration.ZERO);
    Snapshot refused = await(s -> s.engine().state() == State.UNAUTHORIZED);
    ticker.advance(INTERVAL);
    Snapshot later = await(s -> s.engineSamples().size() > refused.engineSamples().size());
    assertEquals(
        State.UNAUTHORIZED, later.engine().state(), "B never passes with A's verification");
  }

  @Test
  void withoutAProfileNothingIsConfigured() throws InterruptedException {
    session.clear();
    ticker.advance(Duration.ZERO);
    Snapshot snapshot =
        await(
            s ->
                s.engine().state() == State.NOT_CONFIGURED
                    && s.airflow().state() == State.NOT_CONFIGURED);
    assertEquals("还没有连接配置", snapshot.engine().summary());
  }

  @Test
  void anAirflowThatNeverHadATriggererIsNotIll() throws InterruptedException {
    String now = java.time.Instant.now().toString();
    backends.airflow.on(
        "GET /api/v2/monitor/health",
        200,
        "{\"metadatabase\":{\"status\":\"healthy\"},"
            + "\"scheduler\":{\"status\":\"healthy\",\"latest_scheduler_heartbeat\":\""
            + now
            + "\"},\"triggerer\":{\"status\":null,\"latest_triggerer_heartbeat\":null}}");
    connect(backends.engine.uri(), FakeBackends.TOKEN, backends.airflow.uri(), "pw");
    Snapshot checked =
        await(s -> s.airflow().state() == State.UP || s.airflow().state() == State.DEGRADED);
    assertEquals(State.UP, checked.airflow().state(), checked.airflow().summary());
  }

  @Test
  void onlyACheckTheUserAskedForSendsRefusedCredentialsAgainBeforeThePauseEnds()
      throws InterruptedException {
    connect(backends.engine.uri(), FakeBackends.TOKEN, backends.airflow.uri(), "wrong");
    awaitPending(INTERVAL);
    assertEquals(1, signIns());
    monitor.refresh();
    ticker.advance(Duration.ZERO);
    awaitPending(INTERVAL);
    assertEquals(1, signIns(), "the pause protects the account from the app's own polling");
    monitor.retry();
    ticker.advance(Duration.ZERO);
    awaitPending(INTERVAL);
    assertEquals(2, signIns(), "the account may have been corrected on the server");
  }

  @Test
  void aTokenIsCheckedAgainAfterAnOutageAndWhenTheUserAsks() throws InterruptedException {
    connect(backends.engine.uri(), FakeBackends.TOKEN, backends.airflow.uri(), "pw");
    await(s -> s.engine().state() == State.UP);
    awaitPending(INTERVAL);
    // Redeployed with another token: the health check, which needs none, answers as before.
    backends.engine.on("GET /health", request -> StubServer.Answer.disconnect());
    ticker.advance(INTERVAL);
    await(s -> s.engine().state() == State.DOWN);
    backends.engine.on("GET /health", 200, "{\"status\":\"UP\",\"service\":\"datacraft-api\"}");
    backends.engine.on("GET /jobs", 401, "{\"error\":\"unauthorized\"}");
    awaitPending(INTERVAL);
    ticker.advance(INTERVAL);
    await(s -> s.engine().state() == State.UNAUTHORIZED);

    backends.engine.on("GET /jobs", 200, "{\"jobs\":[]}");
    monitor.retry();
    ticker.advance(Duration.ZERO);
    await(s -> s.engine().state() == State.UP);
    awaitPending(INTERVAL);
    backends.engine.on("GET /jobs", 401, "{\"error\":\"unauthorized\"}");
    monitor.retry();
    ticker.advance(Duration.ZERO);
    await(s -> s.engine().state() == State.UNAUTHORIZED);
  }

  @Test
  void aCheckUnderWayDoesNotHideTheOneTheUserAskedFor() throws InterruptedException {
    connect(backends.engine.uri(), FakeBackends.TOKEN, backends.airflow.uri(), "pw");
    await(s -> s.engine().state() == State.UP && s.airflow().state() == State.UP);
    awaitPending(INTERVAL);
    String up = "{\"status\":\"UP\",\"service\":\"datacraft-api\"}";
    CountDownLatch arrived = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    backends.engine.on(
        "GET /health",
        request -> {
          arrived.countDown();
          awaitQuietly(release);
          return StubServer.Answer.json(200, up);
        });
    long before = jobLists();
    ticker.advance(INTERVAL);
    assertTrue(arrived.await(30, TimeUnit.SECONDS));
    backends.engine.on("GET /health", 200, up);
    monitor.retry();
    ticker.advance(Duration.ZERO);
    release.countDown();
    awaitPending(INTERVAL);
    assertEquals(before + 1, jobLists(), "the token was not tried again");
  }

  private long jobLists() {
    return backends.engine.requests().stream().filter(r -> r.path().equals("/jobs")).count();
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await(60, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  private long signIns() {
    return backends.airflow.requests().stream().filter(r -> r.path().equals("/auth/token")).count();
  }
}
