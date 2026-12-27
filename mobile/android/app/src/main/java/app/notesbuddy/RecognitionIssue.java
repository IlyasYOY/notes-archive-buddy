package app.notesbuddy;

import java.io.*;
import java.util.*;
import okhttp3.Response;
import org.json.*;

/** Diagnostics cross the bridge as closed codes. Never retain the body, headers or exception text. */
final class RecognitionIssue extends RuntimeException {

  enum Kind {
    KEY,
    ACCESS,
    MODEL,
    RATE,
    QUOTA,
    LIMIT,
    SERVICE,
    REJECTED,
    CONNECT,
    TIMEOUT,
    UNCONFIRMED,
    IMAGE,
    SAVE,
    FORMAT,
    REFUSAL,
    EMPTY,
    PARTIAL,
    LENGTH,
    FILTERED,
  }

  final Kind kind;
  final int http;
  final String code;

  RecognitionIssue(Kind kind) {
    this(kind, 0, "");
  }

  RecognitionIssue(Kind kind, int status) {
    this(kind, status, "");
  }

  private RecognitionIssue(Kind kind, int status, String code) {
    super(kind.name());
    this.kind = kind;
    this.http = status;
    this.code = code;
  }

  boolean pause() {
    return kind == Kind.KEY || kind == Kind.ACCESS;
  }

  static boolean partial(Kind k) {
    return k == Kind.PARTIAL || k == Kind.LENGTH || k == Kind.FILTERED;
  }

  private static final Set<String> codes = Set.of(
    "invalid_api_key",
    "insufficient_permissions",
    "model_not_found",
    "rate_limit_exceeded",
    "rate_limit_error",
    "insufficient_quota",
    "billing_hard_limit_reached",
    "credit_balance_exhausted",
    "server_error",
    "invalid_request_error",
    "unsupported_value",
    "invalid_image",
    "invalid_image_format",
    "image_too_large",
    "context_length_exceeded",
    "content_filter",
    "max_output_tokens"
  );

  static RecognitionIssue service(int status, JSONObject error) {
    String code = error == null ? "" : error.optString("code");
    if (!codes.contains(code)) code = error == null ? "" : error.optString("type");
    if (!codes.contains(code)) code = "";
    Kind reason;
    if (status == 401) reason = Kind.KEY;
    else if (status == 403) reason = Kind.ACCESS;
    else if (status == 429) {
      switch (code) {
        case "rate_limit_exceeded":
        case "rate_limit_error":
          reason = Kind.RATE;
          break;
        case "insufficient_quota":
        case "billing_hard_limit_reached":
        case "credit_balance_exhausted":
          reason = Kind.QUOTA;
          break;
        default:
          reason = Kind.LIMIT;
      }
    } else if (status >= 500 || "server_error".equals(code)) reason = Kind.SERVICE;
    else if ("model_not_found".equals(code)) reason = Kind.MODEL;
    else if ("invalid_api_key".equals(code)) reason = Kind.KEY;
    else if ("insufficient_permissions".equals(code)) reason = Kind.ACCESS;
    else reason = Kind.REJECTED;
    return new RecognitionIssue(reason, status, code);
  }

  static RecognitionIssue from(Response response) {
    JSONObject error = null;
    try {
      error = new JSONObject(response.peekBody(8192).string()).optJSONObject("error");
    } catch (IOException | JSONException ignored) {
      // Even with an unreadable or truncated body the HTTP status is useful.
    }
    return service(response.code(), error);
  }

  static RecognitionIssue parsed(String outcome) {
    switch (outcome) {
      case "LENGTH":
        return new RecognitionIssue(Kind.LENGTH, 0, "max_output_tokens");
      case "FILTERED":
        return new RecognitionIssue(Kind.FILTERED, 0, "content_filter");
      case "PARTIAL":
        return new RecognitionIssue(Kind.PARTIAL);
      case "REFUSAL":
        return new RecognitionIssue(Kind.REFUSAL);
      case "EMPTY":
        return new RecognitionIssue(Kind.EMPTY);
      default:
        return new RecognitionIssue(Kind.FORMAT);
    }
  }
}
