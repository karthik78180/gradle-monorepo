package com.company.fn;

/** A second function in the same module: a module is one deployable that holds n functions. */
public final class AuditHandler {
  public static String handle(String event) {
    return "audited " + event + " in module-a";
  }
}
