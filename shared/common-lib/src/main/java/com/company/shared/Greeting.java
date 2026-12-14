package com.company.shared;

public final class Greeting {
  private Greeting() {}

  public static String of(String name) {
    return "Hello " + name;
  }
}
