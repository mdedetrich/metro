// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.sample.arrow

import arrow.fx.coroutines.resourceScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class RequestGraphResourceTest {
  /** The extension's scope ends first, so its resources are released while the app's stay open. */
  @Test
  fun extensionResourcesAreReleasedBeforeParentResources() = runTest {
    val events = EventLog()

    resourceScope {
      val app = appGraph(AppConfig(), events)

      resourceScope {
        val request = app.requestGraph(this)
        assertSame(app.metrics(), request.session().metrics)
      }

      assertEquals(listOf("request-session"), events.released)
      events.record("request finished")
    }

    val entries = events.entries
    val requestFinished = entries.indexOf("request finished")
    assertTrue(entries.indexOf("release request-session (Completed)") < requestFinished)
    assertEquals(
      events.acquired.size - 1,
      entries.drop(requestFinished).count { it.startsWith("release ") },
    )
  }

  /** A failure inside the extension rolls back only the extension's scope. */
  @Test
  fun extensionFailureLeavesParentResourcesOpen() = runTest {
    val events = EventLog()

    resourceScope {
      val app = appGraph(AppConfig(failOnAcquire = "request-session"), events)
      app.metrics()

      val failure =
        assertFailsWith<IllegalStateException> {
          resourceScope { app.requestGraph(this).session() }
        }

      assertEquals("Failed to acquire request-session", failure.message)
      assertTrue(events.released.isEmpty())
      app.server().run(events)
    }

    assertTrue("serve" in events.entries)
    assertEquals(events.acquired.reversed(), events.released)
  }

  /**
   * Each extension instance acquires its own resources. The parent's are shared and acquired once.
   */
  @Test
  fun eachExtensionAcquiresItsOwnResources() = runTest {
    val events = EventLog()

    resourceScope {
      val app = appGraph(AppConfig(), events)
      val first = resourceScope { app.requestGraph(this).session() }
      val second = resourceScope { app.requestGraph(this).session() }

      assertNotSame(first, second)
      assertSame(first.database, second.database)
    }

    assertEquals(2, events.acquired.count { it == "request-session" })
    assertEquals(2, events.released.count { it == "request-session" })
    assertEquals(1, events.acquired.count { it == "pool:read-write" })
  }

  /**
   * The audit is only requested through `SuspendLazy`, so it's acquired when it's first awaited.
   */
  @Test
  fun extensionAcquiresSuspendLazyResourceOnFirstAwait() = runTest {
    val events = EventLog()

    resourceScope {
      val app = appGraph(AppConfig(), events)

      resourceScope {
        val auditor = app.requestGraph(this).auditor()
        assertTrue("request-audit" !in events.acquired)

        assertSame(auditor.record(events), auditor.record(events))
      }

      assertEquals(listOf("request-audit", "audit-buffer", "request-session"), events.released)
    }
  }
}
