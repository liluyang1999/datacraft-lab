package com.example.datacraft.desktop.api;

/** Why a request to a backend did not produce what was asked for. */
public enum ApiError {
  /**
   * Connection refused, unknown host, network down, or no connection within the connect timeout.
   */
  UNREACHABLE,
  /**
   * The request was sent but no answer came within its time limit. The server may still be working
   * on it: a job run that outlives the wait limit goes on on the engine.
   */
  TIMED_OUT,
  /**
   * The connection broke after the request may have been sent, or a gateway answered for the
   * backend (502, 504, or a 503 that is not the engine's own). Whether the request was carried out
   * is unknown: a job run may be going on.
   */
  INTERRUPTED,
  /** 401: the token, user name or password is missing or wrong. */
  UNAUTHORIZED,
  /** 403: the account may not do this, or the engine refused a cross-origin request. */
  FORBIDDEN,
  /** 404: no such job, DAG, run or task. */
  NOT_FOUND,
  /** The engine's own 503 {@code busy}: every run slot is taken; nothing ran. */
  BUSY,
  /** 429: too many requests; sign-in is limited by Airflow. */
  THROTTLED,
  /** 400, 409 or 422: the request was rejected; the server's explanation is in the detail. */
  REJECTED,
  /** Any other 5xx without a usable body. */
  SERVER,
  /** An answer that is not the documented JSON. */
  PROTOCOL,
  /** An answer larger than the app holds in memory; it was not read. */
  TOO_LARGE;

  /** The server may have carried the request out although no answer to it arrived. */
  public boolean outcomeUnknown() {
    return this == TIMED_OUT || this == INTERRUPTED;
  }

  /** Nothing answered for the backend itself, so it counts as not reachable. */
  public boolean unanswered() {
    return this == UNREACHABLE || outcomeUnknown();
  }
}
