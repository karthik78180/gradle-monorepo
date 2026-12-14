package com.company.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class GreetingTest {
  @Test
  void greets() {
    assertEquals("Hello x", Greeting.of("x"));
    System.out.println("shared test ran on JDK " + Runtime.version().feature());
  }
}
