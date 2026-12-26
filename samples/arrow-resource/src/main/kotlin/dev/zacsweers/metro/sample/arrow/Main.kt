// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.sample.arrow

import arrow.fx.coroutines.resourceScope
import kotlinx.coroutines.runBlocking

fun main() {
  val events = EventLog()
  runBlocking {
    resourceScope {
      val graph = appGraph(AppConfig(), events).bind()
      graph.server().run(events)
    }
  }
  events.entries.forEach(::println)
}
