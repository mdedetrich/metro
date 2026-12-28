// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.sample.arrow

import arrow.fx.coroutines.allocate
import arrow.fx.coroutines.resource
import arrow.fx.coroutines.resourceScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

/**
 * Resources requested only through `SuspendLazy` are acquired on first use and still owned by the
 * graph. The graph acquires them with [ArrowResourceAdapter].
 */
class LazyResourceTest {
  private val lazyResources = listOf("report-client", "report-connection")

  private val closedMessage =
    "Resource ReportClient was requested after its graph started releasing its resources."

  @Test
  fun lazyResourceIsAcquiredOnFirstUse() = runTest {
    val events = EventLog()

    resourceScope {
      val graph = appGraph(AppConfig(), events).bind()
      val job = graph.reportJob()
      assertTrue("report-client" !in events.acquired)

      val first = job.run(events)
      val second = graph.reportJob().run(events)

      assertSame(first, second)
      assertEquals(1, events.acquired.count { it == "report-client" })
    }
  }

  /** Lazy resources were acquired last and depend on eager ones, so they're released first. */
  @Test
  fun lazyResourcesAreReleasedBeforeEagerResources() = runTest {
    val events = EventLog()

    resourceScope {
      val graph = appGraph(AppConfig(), events).bind()
      graph.reportJob().run(events)
    }

    assertEquals(lazyResources, events.released.take(2))
    assertEquals(events.acquired.reversed(), events.released)
    assertEquals("Completed", events.exitCaseOf("report-client"))
  }

  /** A lazy resource that wasn't acquired before the scope ended can't be, so nothing leaks. */
  @Test
  fun lazyResourceAfterCloseFails() = runTest {
    val events = EventLog()

    val graph = resourceScope { appGraph(AppConfig(), events).bind() }
    val failure = assertFailsWith<IllegalStateException> { graph.reportJob().run(events) }

    assertEquals(closedMessage, failure.message)
    assertTrue("report-connection" !in events.acquired)
    assertTrue("report-client" !in events.acquired)
  }

  /**
   * The scope ends at 50ms while the client is still being acquired. Release waits for that
   * acquisition to finish at 100ms, then releases it before the eager resources.
   */
  @Test
  fun inFlightLazyAcquisitionFinishesBeforeRelease() = runTest {
    val events = EventLog()
    val config =
      AppConfig(
        acquireDelay = { name -> if (name == "report-client") 100.milliseconds else Duration.ZERO },
      )

    coroutineScope {
      resourceScope {
        val graph = appGraph(config, events).bind()
        this@coroutineScope.launch { graph.reportJob().run(events) }
        delay(50.milliseconds)
      }
    }

    assertEquals(100, currentTime)
    assertEquals(lazyResources, events.released.take(2))
    assertEquals(events.acquired.reversed(), events.released)
  }

  /** A release that runs after the graph closed can't acquire anything new. */
  @Test
  fun requestDuringTeardownFailsClearly() = runTest {
    val events = EventLog()

    resourceScope {
      lateinit var graph: AppGraph
      // Registered first, so it runs after every eager resource has been released.
      onRelease {
        val result = runCatching { graph.reportJob().run(events) }
        events.record("teardown request: ${result.exceptionOrNull()?.message}")
      }
      graph = appGraph(AppConfig(), events).bind()
    }

    assertEquals(
      "teardown request: $closedMessage",
      events.entries.last(),
    )
    assertTrue("report-client" !in events.acquired)
  }

  /** The client fails after its connection opened. The connection is released straight away. */
  @Test
  fun partialLazyAcquisitionFailureRollsBack() = runTest {
    val events = EventLog()

    resourceScope {
      val graph = appGraph(AppConfig(failOnAcquire = "report-client"), events).bind()

      val failure = assertFailsWith<IllegalStateException> { graph.reportJob().run(events) }

      assertEquals("Failed to acquire report-client", failure.message)
      assertEquals(listOf("report-connection"), events.released)
      assertEquals("Failure", events.exitCaseOf("report-connection"))
    }

    assertEquals(1, events.released.count { it == "report-connection" })
  }

  /**
   * Documents why [ArrowResourceAdapter] uses [allocateSafely]. Arrow's delicate `allocate` drops
   * releases that were installed before a failure, so the connection is never released.
   */
  @OptIn(DelicateCoroutinesApi::class)
  @Test
  fun arrowAllocateLeaksPartialAcquisition() = runTest {
    val events = EventLog()
    val config = AppConfig(failOnAcquire = "report-client")
    val client = resource {
      val connection = tracked("report-connection", config, events) { ReportConnection() }.bind()
      tracked("report-client", config, events) { ReportClient(connection, ObjectStoreClient()) }
        .bind()
    }

    assertFailsWith<IllegalStateException> { client.allocate() }

    assertTrue("report-connection" in events.acquired)
    assertTrue("report-connection" !in events.released)
  }

  /**
   * [allocateSafely] follows `resourceScope`. When the client fails after its connection opened,
   * the connection is released and the original failure is thrown.
   */
  @Test
  fun allocateSafelyRollsBackPartialAcquisition() = runTest {
    val events = EventLog()
    val config = AppConfig(failOnAcquire = "report-client")
    val client = resource {
      val connection = tracked("report-connection", config, events) { ReportConnection() }.bind()
      tracked("report-client", config, events) { ReportClient(connection, ObjectStoreClient()) }
        .bind()
    }

    val failure = assertFailsWith<IllegalStateException> { client.allocateSafely() }

    assertEquals("Failed to acquire report-client", failure.message)
    assertEquals(listOf("report-connection"), events.released)
    assertEquals("Failure", events.exitCaseOf("report-connection"))
  }
}
