package com.example.datacraft.api;

import com.example.datacraft.common.Lifecycle;
import com.example.datacraft.engine.JobCatalog;
import com.example.datacraft.engine.JobExecutionEngine;
import com.example.datacraft.engine.JobExecutionRequest;
import com.example.datacraft.engine.JobExecutionResult;
import com.example.datacraft.engine.JobStatus;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * JSON HTTP API over a {@link JobCatalog}: {@code GET|HEAD /health}, {@code GET|HEAD /status},
 * {@code GET|HEAD /jobs} and {@code POST /jobs/{name}/runs?lifecycle=dev&key=value}.
 *
 * <p>A run answers with the result JSON: 200 when it SUCCEEDED, 500 when it FAILED (including job
 * parameter rejections). Malformed requests (job path, lifecycle, percent-escapes that are not
 * UTF-8, raw non-ASCII query bytes that reach the handler) get 400 {@code invalid_request}. A
 * request target that {@link URI} itself rejects (a bad percent-escape, or raw bytes such as
 * unencoded UTF-8 for {@code €}) is refused by the JDK server before any handler runs, with its
 * plain HTML 400. Runs sent with an {@code Origin} header (from a browser) get 403; unknown routes
 * and jobs get 404; other methods get 405 with {@code Allow}; an unexpected handler failure gets
 * 500 {@code internal_error}.
 *
 * <p>When the configuration carries a token, every request under {@code /jobs} and {@code /status}
 * must present it as {@code Authorization: Bearer <token>} and gets 401 {@code unauthorized}
 * otherwise, before anything else about the request is checked; {@code /health} stays open for
 * health checks. {@code /status} reports the version, the uptime, the runs in progress (job names
 * and start times only) and the run counters since the server started. At most {@link
 * EngineHttpServerConfig#maxConcurrentRuns()} runs are in progress at one time: a further run
 * request gets 503 {@code busy} with {@code Retry-After} and runs nothing.
 *
 * <p>A run takes its parameters from the query. A body sent with it is read and thrown away before
 * the run takes its place, up to {@link #MAX_IGNORED_BODY_BYTES}; a longer one gets 413 {@code
 * request_too_large}. So a request that is slow to arrive holds no place, and the limit of {@link
 * #limitRequestArrival()} ends with the request instead of cutting off the run that follows it.
 */
public final class EngineHttpServer implements AutoCloseable {

  /**
   * Drain window on close; with the 1 s executor wait it stays below Docker's 10 s stop timeout.
   */
  private static final int STOP_GRACE_SECONDS = 8;

  /** The longest body a run request may carry although nothing in it is used. */
  static final int MAX_IGNORED_BODY_BYTES = 64 * 1024;

  /** The JDK server's limit, in seconds, on how long a request may take to arrive in full. */
  static final String REQUEST_ARRIVAL_PROPERTY = "sun.net.httpserver.maxReqTime";

  /** The limit {@link #limitRequestArrival()} sets when the JVM was started without one. */
  static final int REQUEST_ARRIVAL_SECONDS = 30;

  private static final System.Logger LOGGER = System.getLogger(EngineHttpServer.class.getName());

  /** What a client is asked for when it presents no token or a wrong one. */
  private static final String CHALLENGE = "Bearer realm=\"datacraft-api\"";

  private final HttpServer server;
  private final ExecutorService executorService;

  /**
   * A platform thread for each run, at most {@link #maxConcurrentRuns} of them. Requests are
   * answered on virtual threads, which share a few carriers and give one up only when they wait. A
   * run may compute for minutes without waiting; on a virtual thread, as many of them as there are
   * processors would keep every other request, the health check included, from being answered. A
   * fresh thread each time, because Spark leaves its session in thread-locals.
   */
  private final ExecutorService runThreads =
      Executors.newThreadPerTaskExecutor(
          Thread.ofPlatform().daemon().name("datacraft-run-", 1).factory());

  private final Predicate<HttpExchange> authorized;
  private final Semaphore runPermits;
  private final int maxConcurrentRuns;
  private final RunActivity activity = new RunActivity(Clock.systemUTC());

  /** Set when {@link #close()} begins; from then on no run is started. */
  private volatile boolean closing;

  private EngineHttpServer(
      HttpServer server,
      ExecutorService executorService,
      Predicate<HttpExchange> authorized,
      int maxConcurrentRuns) {
    this.server = server;
    this.executorService = executorService;
    this.authorized = authorized;
    this.runPermits = new Semaphore(maxConcurrentRuns);
    this.maxConcurrentRuns = maxConcurrentRuns;
  }

  /**
   * Gives a request {@value #REQUEST_ARRIVAL_SECONDS} seconds to arrive in full, headers and body;
   * after that the server closes its connection. The JDK server has no limit of its own, so without
   * one a caller that never finishes a request keeps its connection for good.
   *
   * <p>The limit is a system property the JDK reads once, for every server of the process. It is
   * therefore the process's decision, taken before its first server starts, and a value given with
   * {@code -D} stays.
   */
  public static void limitRequestArrival() {
    if (System.getProperty(REQUEST_ARRIVAL_PROPERTY) == null) {
      System.setProperty(REQUEST_ARRIVAL_PROPERTY, Integer.toString(REQUEST_ARRIVAL_SECONDS));
    }
  }

  public static EngineHttpServer start(EngineHttpServerConfig config, JobCatalog catalog)
      throws IOException {
    JobExecutionEngine engine = new JobExecutionEngine(catalog);
    // Resolve once and validate the exact address that will be bound. The API boundary must be
    // safe for direct library callers too, independently of the CLI's data-root checks.
    InetSocketAddress address = new InetSocketAddress(config.host(), config.port());
    if (config.apiToken().isEmpty()
        && (address.getAddress() == null || !address.getAddress().isLoopbackAddress())) {
      throw new IOException("HTTP API requires a token when binding outside loopback.");
    }
    HttpServer server = HttpServer.create(address, config.backlog());
    ExecutorService executorService = Executors.newVirtualThreadPerTaskExecutor();
    EngineHttpServer engineHttpServer =
        new EngineHttpServer(
            server,
            executorService,
            config.apiToken().map(EngineHttpServer::bearer).orElse(exchange -> true),
            config.maxConcurrentRuns());

    server.createContext("/health", guarded(exchange -> engineHttpServer.handleHealth(exchange)));
    server.createContext(
        "/status", guarded(exchange -> engineHttpServer.handleStatus(exchange, catalog)));
    server.createContext(
        "/jobs", guarded(exchange -> engineHttpServer.handleJobs(exchange, catalog, engine)));
    // Longest-prefix matching keeps /health, /status and /jobs on their handlers; any other path
    // gets the JSON error contract instead of the JDK's HTML 404.
    server.createContext(
        "/",
        guarded(exchange -> HttpJsonResponse.write(exchange, 404, EngineJson.error("not_found"))));
    server.setExecutor(executorService);
    server.start();
    return engineHttpServer;
  }

  public URI uri(String path) {
    String host = server.getAddress().getHostString();
    if (host.contains(":")) {
      host = "[" + host + "]";
    }
    return URI.create("http://" + host + ":" + server.getAddress().getPort() + path);
  }

  /**
   * Stops accepting connections at once, then waits up to 8 s for in-flight exchanges (returning as
   * soon as they finish) before closing every connection; runs still going after that are cut off.
   * The JDK server also waits out the full 8 s when a client disconnects while the drain starts. It
   * keeps reading requests from the connections it already has, so a run requested during the wait
   * is refused with 503 instead of being started and then cut off.
   */
  @Override
  public void close() {
    close(STOP_GRACE_SECONDS);
  }

  /** Closes like {@link #close()}, but waits up to {@code graceSeconds} for in-flight exchanges. */
  void close(int graceSeconds) {
    closing = true;
    server.stop(graceSeconds);
    executorService.shutdown();
    try {
      if (!executorService.awaitTermination(1, TimeUnit.SECONDS)) {
        executorService.shutdownNow();
      }
    } catch (InterruptedException exception) {
      executorService.shutdownNow();
      Thread.currentThread().interrupt();
    }
    runThreads.shutdownNow();
  }

  /**
   * Answers and closes the exchange whatever the handler throws. The JDK server closes the
   * connection without a response on a RuntimeException, and neither answers nor closes it on an
   * Error, so the client would wait forever.
   */
  private static HttpHandler guarded(HttpHandler handler) {
    return exchange -> {
      try {
        handler.handle(exchange);
      } catch (RuntimeException | Error failure) {
        if (failure instanceof RuntimeException) {
          // Raw path: no query parameter values, and no decoded CR/LF in the log line.
          LOGGER.log(
              System.Logger.Level.ERROR,
              "Request "
                  + exchange.getRequestMethod()
                  + " "
                  + exchange.getRequestURI().getRawPath()
                  + " failed",
              failure);
        }
        try {
          HttpJsonResponse.write(exchange, 500, EngineJson.error("internal_error"));
        } catch (IOException | RuntimeException writeFailure) {
          // Headers already sent or the client is gone: closing is all that is left.
          failure.addSuppressed(writeFailure);
          exchange.close();
        }
        if (failure instanceof Error error) {
          // Rethrown so the thread's uncaught-exception handler prints it. A job run only gets here
          // with a VirtualMachineError; the engine turns every other Throwable into a result.
          throw error;
        }
      }
    };
  }

  private static boolean isGetOrHead(String method) {
    return "GET".equals(method) || "HEAD".equals(method);
  }

  private void handleHealth(HttpExchange exchange) throws IOException {
    if (!"/health".equals(exchange.getRequestURI().getPath())) {
      HttpJsonResponse.write(exchange, 404, EngineJson.error("not_found"));
      return;
    }
    if (!isGetOrHead(exchange.getRequestMethod())) {
      exchange.getResponseHeaders().set("Allow", "GET, HEAD");
      HttpJsonResponse.write(exchange, 405, EngineJson.error("method_not_allowed"));
      return;
    }
    HttpJsonResponse.write(exchange, 200, EngineJson.health());
  }

  private void handleStatus(HttpExchange exchange, JobCatalog catalog) throws IOException {
    // The token first, as for /jobs: the status names jobs and says how busy the server is.
    if (!authorized.test(exchange)) {
      exchange.getResponseHeaders().set("WWW-Authenticate", CHALLENGE);
      HttpJsonResponse.write(exchange, 401, EngineJson.error("unauthorized"));
      return;
    }
    if (!"/status".equals(exchange.getRequestURI().getPath())) {
      HttpJsonResponse.write(exchange, 404, EngineJson.error("not_found"));
      return;
    }
    if (!isGetOrHead(exchange.getRequestMethod())) {
      exchange.getResponseHeaders().set("Allow", "GET, HEAD");
      HttpJsonResponse.write(exchange, 405, EngineJson.error("method_not_allowed"));
      return;
    }
    HttpJsonResponse.write(
        exchange,
        200,
        EngineJson.status(activity.snapshot(), catalog.jobs().size(), maxConcurrentRuns));
  }

  private void handleJobs(HttpExchange exchange, JobCatalog catalog, JobExecutionEngine engine)
      throws IOException {
    // First, so a caller without the token learns nothing about jobs, methods or parameters.
    if (!authorized.test(exchange)) {
      exchange.getResponseHeaders().set("WWW-Authenticate", CHALLENGE);
      HttpJsonResponse.write(exchange, 401, EngineJson.error("unauthorized"));
      return;
    }
    String path = exchange.getRequestURI().getPath();
    if ("/jobs".equals(path)) {
      if (isGetOrHead(exchange.getRequestMethod())) {
        HttpJsonResponse.write(exchange, 200, EngineJson.jobs(catalog));
      } else {
        exchange.getResponseHeaders().set("Allow", "GET, HEAD");
        HttpJsonResponse.write(exchange, 405, EngineJson.error("method_not_allowed"));
      }
      return;
    }
    if (path.startsWith("/jobs/") && path.endsWith("/runs")) {
      if (!"POST".equals(exchange.getRequestMethod())) {
        exchange.getResponseHeaders().set("Allow", "POST");
        HttpJsonResponse.write(exchange, 405, EngineJson.error("method_not_allowed"));
        return;
      }
      // Browsers attach Origin to every POST, including DNS-rebound same-origin ones; curl,
      // java.net.http and Airflow do not. Loopback binding alone cannot stop a local browser.
      if (exchange.getRequestHeaders().containsKey("Origin")) {
        HttpJsonResponse.write(exchange, 403, EngineJson.error("cross_origin_forbidden"));
        return;
      }
      JobExecutionRequest request;
      try {
        request = runRequest(exchange.getRequestURI());
      } catch (IllegalArgumentException exception) {
        HttpJsonResponse.write(exchange, 400, EngineJson.error("invalid_request"));
        return;
      }
      runJob(exchange, catalog, engine, request);
      return;
    }
    HttpJsonResponse.write(exchange, 404, EngineJson.error("not_found"));
  }

  /**
   * Reads the job name, the lifecycle and the parameters of a run request. Nothing after this step
   * answers 400, so an IllegalArgumentException from the catalog or a response is a 500.
   *
   * @throws IllegalArgumentException when the job path, the lifecycle or the query is malformed
   */
  private static JobExecutionRequest runRequest(URI uri) {
    // URI.getPath() replaces malformed UTF-8 with U+FFFD, which could name a different job.
    // Decode the raw path strictly and exactly once; '+' remains a literal path character.
    String path = decode(uri.getRawPath(), false);
    if (path.length() <= "/jobs/".length() + "/runs".length()) {
      throw new IllegalArgumentException("Missing job name.");
    }
    String jobName = path.substring("/jobs/".length(), path.length() - "/runs".length());
    if (jobName.isBlank() || jobName.contains("/")) {
      throw new IllegalArgumentException("Invalid job path.");
    }
    Map<String, String> query = parseQuery(uri.getRawQuery());
    Lifecycle lifecycle = Lifecycle.fromName(query.getOrDefault("lifecycle", "dev"));
    query.remove("lifecycle");
    return JobExecutionRequest.of(jobName, lifecycle, query);
  }

  private void runJob(
      HttpExchange exchange,
      JobCatalog catalog,
      JobExecutionEngine engine,
      JobExecutionRequest request)
      throws IOException {
    if (catalog.find(request.jobName()).isEmpty()) {
      HttpJsonResponse.write(exchange, 404, EngineJson.error("unknown_job"));
      return;
    }
    if (!discardBody(exchange)) {
      HttpJsonResponse.write(exchange, 413, EngineJson.error("request_too_large"));
      return;
    }
    // No queue: a request beyond the limit is told to come back instead of holding a thread and
    // a connection for as long as the runs ahead of it take. So is one that arrives while the
    // server closes, on a connection it accepted earlier.
    if (closing || !runPermits.tryAcquire()) {
      activity.rejected();
      exchange.getResponseHeaders().set("Retry-After", "1");
      HttpJsonResponse.write(exchange, 503, EngineJson.error("busy"));
      return;
    }
    boolean succeeded = false;
    JobExecutionResult result;
    long run = activity.begin(request.jobName());
    try {
      result = execute(engine, request);
      succeeded = result.status() == JobStatus.SUCCEEDED;
    } finally {
      // The place is given back last: a run that took it earlier would be listed beside this one,
      // and /status would report more active runs than the limit allows.
      activity.end(run, succeeded);
      runPermits.release();
    }
    HttpJsonResponse.write(exchange, succeeded ? 200 : 500, EngineJson.result(result));
  }

  /** Runs the job on a thread of its own and waits for it; interrupting the wait interrupts it. */
  private JobExecutionResult execute(JobExecutionEngine engine, JobExecutionRequest request) {
    Future<JobExecutionResult> run = runThreads.submit(() -> engine.execute(request));
    try {
      return run.get();
    } catch (InterruptedException interrupted) {
      run.cancel(true);
      Thread.currentThread().interrupt();
      throw new IllegalStateException("The server closed before the run ended.", interrupted);
    } catch (ExecutionException failure) {
      // The engine turns every failure into a result except a VirtualMachineError.
      if (failure.getCause() instanceof Error error) {
        throw error;
      }
      throw new IllegalStateException("The run broke off.", failure.getCause());
    }
  }

  /**
   * Reads the request's body to its end without keeping it; false when it is longer than {@link
   * #MAX_IGNORED_BODY_BYTES}. The JDK server counts a request as arrived only once its body has
   * been read, and its arrival limit would otherwise run on through the job.
   */
  private static boolean discardBody(HttpExchange exchange) throws IOException {
    InputStream body = exchange.getRequestBody();
    byte[] buffer = new byte[8 * 1024];
    int total = 0;
    for (int read = body.read(buffer); read >= 0; read = body.read(buffer)) {
      total += read;
      if (total > MAX_IGNORED_BODY_BYTES) {
        return false;
      }
    }
    return true;
  }

  /**
   * Accepts a request that carries exactly one {@code Authorization} header whose value is {@code
   * Bearer <token>}. Both sides are compared as SHA-256 digests: they have one length, so the time
   * the comparison takes says nothing about the token, and the server keeps no copy of the token
   * itself.
   */
  private static Predicate<HttpExchange> bearer(String token) {
    byte[] expected = sha256(token);
    return exchange -> {
      List<String> values = exchange.getRequestHeaders().get("Authorization");
      if (values == null || values.size() != 1) {
        return false;
      }
      String value = values.get(0);
      // The scheme name is case-insensitive (RFC 9110) and one or more spaces follow it.
      String scheme = "Bearer ";
      if (!value.regionMatches(true, 0, scheme, 0, scheme.length())) {
        return false;
      }
      return MessageDigest.isEqual(expected, sha256(value.substring(scheme.length()).strip()));
    };
  }

  private static byte[] sha256(String value) {
    try {
      // The JDK server maps each header byte to one char, so ISO-8859-1 restores the bytes sent.
      return MessageDigest.getInstance("SHA-256")
          .digest(value.getBytes(StandardCharsets.ISO_8859_1));
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("Every Java platform provides SHA-256.", exception);
    }
  }

  private static String decode(String value, boolean queryComponent) {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    for (int i = 0; i < value.length(); ) {
      char ch = value.charAt(i);
      if (ch == '%') {
        if (i + 2 >= value.length()) {
          throw new IllegalArgumentException("Incomplete URL escape.");
        }
        int high = Character.digit(value.charAt(i + 1), 16);
        int low = Character.digit(value.charAt(i + 2), 16);
        if (high < 0 || low < 0) {
          throw new IllegalArgumentException("Invalid URL escape.");
        }
        bytes.write((high << 4) | low);
        i += 3;
      } else {
        // The JDK server maps each raw request-line byte to one char, so a char above 0x7F is a
        // byte of unencoded UTF-8; re-encoding it would silently double-decode the value.
        if (ch > 0x7F) {
          throw new IllegalArgumentException("URI component must be percent-encoded UTF-8.");
        }
        bytes.write(ch == '+' && queryComponent ? ' ' : ch);
        i++;
      }
    }
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes.toByteArray()))
          .toString();
    } catch (CharacterCodingException exception) {
      throw new IllegalArgumentException("URI component must use UTF-8.", exception);
    }
  }

  private static Map<String, String> parseQuery(String rawQuery) {
    TreeMap<String, String> parameters = new TreeMap<>();
    if (rawQuery == null || rawQuery.isBlank()) {
      return parameters;
    }
    for (String pair : rawQuery.split("&")) {
      String[] parts = pair.split("=", 2);
      String key = decode(parts[0], true);
      String value = parts.length == 2 ? decode(parts[1], true) : "";
      if (!key.isBlank()) {
        parameters.put(key, value);
      }
    }
    return parameters;
  }
}
