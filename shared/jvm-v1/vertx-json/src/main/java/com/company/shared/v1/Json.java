package com.company.shared.v1;

import com.company.shared.Greeting;
import io.vertx.core.json.JsonObject;

public final class Json {
  private Json() {}

  public static JsonObject greeting(String name) {
    return new JsonObject().put("message", Greeting.of(name));
  }
}
