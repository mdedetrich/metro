// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.sample.arrow

import arrow.fx.coroutines.resourceScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.milliseconds
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

class AppGraphResourceTest {
  /** Each resource and the resources it depends on directly. */
  private val dependencies =
    mapOf(
      "metrics" to listOf("pool:read-write", "pool:read-only"),
      "health-probes" to listOf("health-dispatcher", "pool:read-only"),
      "ingest" to listOf("pool:read-write", "object-store"),
      "batch" to listOf("pool:read-write", "ingest"),
      "server" to listOf("batch", "health-probes", "metrics"),
      "report-exporter" to listOf("object-store"),
    )

  private val serverResources =
    listOf(
      "pool:read-write",
      "pool:read-only",
      "metrics",
      "health-dispatcher",
      "health-probes",
      "object-store",
      "ingest",
      "batch",
      "server",
    )

  private fun assertDependentsReleasedFirst(events: EventLog) {
    val released = events.released
    for (entry in dependencies) {
      val dependent = entry.key
      if (dependent !in released) {
        continue
      }

      for (dependency in entry.value) {
        assertTrue(
          released.indexOf(dependent) < released.indexOf(dependency),
          "$dependent should be released before $dependency. Released: $released",
        )
      }
    }
  }

  @Test
  fun releasesInReverseAcquisitionOrder() = runTest {
    val events = EventLog()

    resourceScope {
      val graph = appGraph(AppConfig(), events).bind()
      graph.server().run(events)
    }

    assertEquals(serverResources.toSet(), events.acquired.toSet())
    assertEquals(events.acquired.reversed(), events.released)
    assertEquals("Completed", events.exitCaseOf("pool:read-write"))
    assertDependentsReleasedFirst(events)
  }

  @Test
  fun scopedResourceIsAcquiredOnce() = runTest {
    val events = EventLog()

    resourceScope {
      val graph = appGraph(AppConfig(), events).bind()
      graph.server()
      graph.server()
    }

    assertEquals(1, events.acquired.count { it == "pool:read-write" })
    assertEquals(1, events.released.count { it == "pool:read-write" })
  }

  @Test
  fun failedAcquisitionRollsBackEarlierResources() = runTest {
    val events = EventLog()

    val failure =
      assertFailsWith<IllegalStateException> {
        resourceScope { appGraph(AppConfig(failOnAcquire = "batch"), events).bind() }
      }

    assertEquals("Failed to acquire batch", failure.message)
    assertTrue("batch" !in events.acquired)
    assertTrue("server" !in events.acquired)
    assertTrue("ingest" in events.acquired)
    assertEquals(events.acquired.reversed(), events.released)
    assertEquals("Failure", events.exitCaseOf("ingest"))
    assertDependentsReleasedFirst(events)
  }

  @Test
  fun cancellationReleasesEverything() = runTest {
    val events = EventLog()
    val started = CompletableDeferred<Unit>()

    val job = launch {
      resourceScope {
        appGraph(AppConfig(), events).bind()
        started.complete(Unit)
        awaitCancellation()
      }
    }
    started.await()
    job.cancelAndJoin()

    assertEquals(events.acquired.reversed(), events.released)
    assertEquals("Cancelled", events.exitCaseOf("server"))
  }

  /** A resource nothing acquires eagerly still works while the scope is open, and is released. */
  @Test
  fun lazyResourceInsideScopeIsReleased() = runTest {
    val events = EventLog()

    resourceScope {
      val graph = appGraph(AppConfig(), events).bind()
      graph.reportExporter()
    }

    assertTrue("report-exporter" in events.acquired)
    assertEquals(events.acquired.reversed(), events.released)
    assertDependentsReleasedFirst(events)
  }

  /**
   * Documents the gap that motivates eager acquisition. [ReportExporter] isn't reachable from the
   * server, so nothing acquires it while the scope is open. Requesting it after the scope ends
   * installs it into the released scope. Arrow accepts that, so its release never runs. It's also
   * built from an [ObjectStoreClient] that was already released.
   */
  @Test
  fun lazyResourceAfterScopeEndsLeaks() = runTest {
    val events = EventLog()

    val graph = resourceScope { appGraph(AppConfig(), events).bind() }
    val exporter = graph.reportExporter()

    assertTrue("report-exporter" in events.acquired)
    assertTrue("report-exporter" !in events.released)
    assertTrue("object-store" in events.released)
    assertSame(graph.objectStoreResource(), exporter.objectStore)
  }

  /**
   * A failing release doesn't stop the others. Arrow runs every finalizer and rethrows the failure
   * once they're done. Graph lifecycle callbacks stop at the first close callback that fails.
   */
  @Test
  fun releaseFailureStillReleasesEverything() = runTest {
    val events = EventLog()

    val failure =
      assertFailsWith<IllegalStateException> {
        resourceScope { appGraph(AppConfig(failOnRelease = setOf("batch")), events).bind() }
      }

    assertEquals("Failed to release batch", failure.message)
    assertEquals(serverResources.toSet(), events.released.toSet())
    assertEquals(events.acquired.reversed(), events.released)
    assertDependentsReleasedFirst(events)
  }

  /** The first release that fails is thrown. Later release failures are attached as suppressed. */
  @Test
  fun laterReleaseFailuresAreSuppressed() = runTest {
    val events = EventLog()
    val config = AppConfig(failOnRelease = setOf("batch", "metrics"))

    val failure =
      assertFailsWith<IllegalStateException> { resourceScope { appGraph(config, events).bind() } }

    // The server requests metrics after batch, so metrics is released first.
    assertTrue(events.released.indexOf("metrics") < events.released.indexOf("batch"))
    assertEquals("Failed to release metrics", failure.message)
    assertEquals(listOf("Failed to release batch"), failure.suppressed.map { it.message })
    assertEquals(serverResources.toSet(), events.released.toSet())
  }

  /** When the scope's body fails, that failure is thrown and release failures are suppressed. */
  @Test
  fun releaseFailureIsSuppressedByBodyFailure() = runTest {
    val events = EventLog()

    val failure =
      assertFailsWith<IllegalStateException> {
        resourceScope {
          appGraph(AppConfig(failOnRelease = setOf("batch")), events).bind()
          error("Request failed")
        }
      }

    assertEquals("Request failed", failure.message)
    assertEquals(listOf("Failed to release batch"), failure.suppressed.map { it.message })
    assertEquals("Failure", events.exitCaseOf("batch"))
    assertEquals(serverResources.toSet(), events.released.toSet())
  }

  @Test
  fun parallelAcquisitionOverlapsIndependentResources() = runTest {
    val config = AppConfig(acquireDelay = { 100.milliseconds })

    val sequentialStart = currentTime
    resourceScope { appGraph(config, EventLog(), Acquisition.Sequential).bind() }
    val sequentialTime = currentTime - sequentialStart

    val parallelStart = currentTime
    resourceScope { appGraph(config, EventLog(), Acquisition.Parallel()).bind() }
    val parallelTime = currentTime - parallelStart

    // Nine resources, one after another.
    assertEquals(900, sequentialTime)
    // The longest dependency chain: read-write pool, ingest, batch, server.
    assertEquals(400, parallelTime)
  }

  @Test
  fun parallelAcquisitionReleasesDependentsFirst() = runTest {
    val events = EventLog()
    val config = AppConfig(acquireDelay = { 100.milliseconds })

    resourceScope { appGraph(config, events, Acquisition.Parallel()).bind() }

    assertEquals(serverResources.toSet(), events.acquired.toSet())
    assertEquals(events.acquired.reversed(), events.released)
    assertDependentsReleasedFirst(events)
    assertTrue(events.released.all { events.exitCaseOf(it) == "Completed" })
  }

  /**
   * The health probes fail at 150ms. Metrics started at 100ms and takes 300ms. Arrow acquires under
   * `NonCancellable`, so metrics still finishes and registers its release before the scope rolls
   * everything back.
   */
  @Test
  fun parallelFailureReleasesInFlightAcquisitions() = runTest {
    val events = EventLog()
    val config =
      AppConfig(
        failOnAcquire = "health-probes",
        acquireDelay = { name ->
          when (name) {
            "health-dispatcher" -> 150.milliseconds
            "metrics" -> 300.milliseconds
            else -> 100.milliseconds
          }
        },
      )

    val failure =
      assertFailsWith<IllegalStateException> {
        resourceScope { appGraph(config, events, Acquisition.Parallel()).bind() }
      }

    assertEquals("Failed to acquire health-probes", failure.message)
    assertEquals(400, currentTime)
    assertTrue("metrics" in events.acquired)
    assertTrue("batch" !in events.acquired)
    assertTrue("server" !in events.acquired)
    assertEquals(events.acquired.reversed(), events.released)
    assertEquals("Failure", events.exitCaseOf("metrics"))
    assertDependentsReleasedFirst(events)
  }

  /**
   * With one permit, a coroutine that needs a resource nobody has started acquires it itself, so
   * waiting never blocks on a coroutine that can't run.
   */
  @Test
  fun parallelAcquisitionWithOnePermitDoesNotDeadlock() = runTest {
    val events = EventLog()
    val config = AppConfig(acquireDelay = { 100.milliseconds })

    resourceScope { appGraph(config, events, Acquisition.Parallel(concurrency = 1)).bind() }

    assertEquals(900, currentTime)
    assertEquals(serverResources.toSet(), events.acquired.toSet())
    assertEquals(events.acquired.reversed(), events.released)
  }
}
