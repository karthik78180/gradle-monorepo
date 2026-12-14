package com.company.fn;

import java.util.List;

/** Uses unnamed variables (final in JDK 22) so this file only compiles with --release >= 22. */
final class Jdk25Only {
  static int count(List<String> items) {
    int n = 0;
    for (String _ : items) {
      n++;
    }
    return n;
  }
}
