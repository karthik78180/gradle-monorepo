package com.company.shared.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class JsonTest {
  @Test
  void buildsGreeting() {
    assertEquals("Hello Ada", Json.greeting("Ada").getString("message"));
    assertEquals(25, Runtime.version().feature(), "test JVM must be the platform version's toolchain");
  }
}
