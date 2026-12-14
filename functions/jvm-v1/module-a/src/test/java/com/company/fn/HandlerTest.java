package com.company.fn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HandlerTest {
  @Test
  void runsOnTheLineJdk() {
    assertEquals(21, Runtime.version().feature(), "test JVM must be the platform version's toolchain");
    assertTrue(Handler.handle("x").contains("module-a"));
    assertTrue(AuditHandler.handle("e").contains("module-a"));
  }
}
