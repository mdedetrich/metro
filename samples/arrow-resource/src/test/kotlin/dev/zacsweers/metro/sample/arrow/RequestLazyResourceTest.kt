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

/**
 * The request graph declares its own lazy resource. It uses the request's scope, so it's released
 * with the request.
 */
class RequestLazyResourceTest {
  private val auditResources = listOf("request-audit", "audit-buffer")

  @Test
  fun lazyRequestResourceIsAcquiredOnFirstUse() = runTest {
    val events = EventLog()

    resourceScope {
      val app = appGraph(AppConfig(), events).bind()

      resourceScope {
        val request = app.requestGraph().bind()
        assertTrue("request-audit" !in events.acquired)

        val first = request.auditor().record(events)
        val second = request.auditor().record(events)

        assertSame(first, second)
        assertSame(request.session, first.session)
        assertEquals(1, events.acquired.count { it == "request-audit" })
      }
    }
  }

  /** The audit is released with its request, before the session it depends on. */
  @Test
  fun lazyRequestResourceIsReleasedWithItsRequest() = runTest {
    val events = EventLog()

    resourceScope {
      val app = appGraph(AppConfig(), events).bind()

      resourceScope { app.requestGraph().bind().auditor().record(events) }

      assertEquals(auditResources + "request-session", events.released)
      assertEquals("Completed", events.exitCaseOf("request-audit"))
    }

    assertEquals(events.acquired.reversed(), events.released)
  }

  @Test
  fun unusedLazyRequestResourceIsNeverAcquired() = runTest {
    val events = EventLog()

    resourceScope {
      val app = appGraph(AppConfig(), events).bind()
      resourceScope { app.requestGraph().bind().session }
    }

    assertTrue(auditResources.none { it in events.acquired })
  }

  @Test
  fun eachRequestAcquiresItsOwnLazyResource() = runTest {
    val events = EventLog()

    resourceScope {
      val app = appGraph(AppConfig(), events).bind()
      val first = resourceScope { app.requestGraph().bind().auditor().record(events) }
      val second = resourceScope { app.requestGraph().bind().auditor().record(events) }

      assertNotSame(first, second)
      assertEquals(2, events.released.count { it == "request-audit" })
    }
  }

  /** The request's scope already ended, so its audit can't be acquired. The app is unaffected. */
  @Test
  fun lazyRequestResourceAfterRequestEndsFails() = runTest {
    val events = EventLog()

    resourceScope {
      val app = appGraph(AppConfig(), events).bind()
      val request = resourceScope { app.requestGraph().bind() }

      val failure = assertFailsWith<IllegalStateException> { request.auditor().record(events) }

      assertEquals(
        "Resource RequestAudit was requested after its graph started releasing its resources.",
        failure.message,
      )
      assertTrue(auditResources.none { it in events.acquired })
      app.server.run(events)
    }

    assertTrue("serve" in events.entries)
  }

  /** The audit fails after its buffer opened. The adapter releases the buffer straight away. */
  @Test
  fun partialLazyRequestFailureRollsBack() = runTest {
    val events = EventLog()

    resourceScope {
      val app = appGraph(AppConfig(failOnAcquire = "request-audit"), events).bind()

      resourceScope {
        val request = app.requestGraph().bind()
        val failure = assertFailsWith<IllegalStateException> { request.auditor().record(events) }

        assertEquals("Failed to acquire request-audit", failure.message)
        assertEquals(listOf("audit-buffer"), events.released)
        assertEquals("Failure", events.exitCaseOf("audit-buffer"))
      }
    }

    assertEquals(1, events.released.count { it == "audit-buffer" })
  }
}
