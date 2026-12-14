package com.company.fn;

import com.company.shared.Greeting;

public final class Handler {
  public static String handle(String name) {
    return Greeting.of(name) + " from module-c on Java " + Runtime.version().feature();
  }
}
