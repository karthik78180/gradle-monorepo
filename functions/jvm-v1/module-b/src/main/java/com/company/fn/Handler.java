package com.company.fn;

import com.company.shared.Greeting;
import com.company.shared.v1.Json;

public final class Handler {
  public static String handle(String name) {
    return Greeting.of(name) + " from module-b on Java " + Runtime.version().feature();
  }

  public static String json(String name) {
    return Json.greeting(name).encode();
  }
}
