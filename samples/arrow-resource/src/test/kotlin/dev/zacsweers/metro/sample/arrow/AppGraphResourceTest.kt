// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.sample.arrow

import arrow.fx.coroutines.resourceScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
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

  /** Every resource the graph acquires during creation. */
  private val eagerResources =
    setOf(
      "pool:read-write",
      "pool:read-only",
      "metrics",
      "health-dispatcher",
      "health-probes",
      "object-store",
      "ingest",
      "batch",
      "server",
      "report-exporter",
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
      graph.server.run(events)
    }

    assertEquals(eagerResources, events.acquired.toSet())
    assertEquals(events.acquired.reversed(), events.released)
    assertEquals("Completed", events.exitCaseOf("pool:read-write"))
    assertDependentsReleasedFirst(events)
  }

  @Test
  fun scopedResourceIsAcquiredOnce() = runTest {
    val events = EventLog()

    resourceScope {
      val graph = appGraph(AppConfig(), events).bind()
      graph.server
      graph.server
    }

    assertEquals(1, events.acquired.count { it == "pool:read-write" })
    assertEquals(1, events.released.count { it == "pool:read-write" })
  }

  /** Nothing the server needs reaches the exporter. The graph acquires it anyway. */
  @Test
  fun everyResourceIsAcquiredDuringCreation() = runTest {
    val events = EventLog()

    resourceScope {
      appGraph(AppConfig(), events).bind()
      assertEquals(eagerResources, events.acquired.toSet())
    }

    assertEquals(eagerResources, events.released.toSet())
  }

  /**
   * The graph can't hand out a resource after its scope ends without acquiring it. Reading one
   * returns the instance acquired during creation, which the scope already released.
   */
  @Test
  fun readingAfterScopeEndsDoesNotAcquire() = runTest {
    val events = EventLog()

    val graph = resourceScope { appGraph(AppConfig(), events).bind() }
    val acquiredBefore = events.acquired
    graph.reportExporter

    assertEquals(acquiredBefore, events.acquired)
    assertTrue("report-exporter" in events.released)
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

  /**
   * A failing release doesn't stop the others. Arrow runs every finalizer and rethrows the failure
   * once they're done.
   */
  @Test
  fun releaseFailureStillReleasesEverything() = runTest {
    val events = EventLog()

    val failure =
      assertFailsWith<IllegalStateException> {
        resourceScope { appGraph(AppConfig(failOnRelease = setOf("batch")), events).bind() }
      }

    assertEquals("Failed to release batch", failure.message)
    assertEquals(eagerResources, events.released.toSet())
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

    val failedReleases = events.released.filter { it in config.failOnRelease }
    val first = failedReleases[0]
    val second = failedReleases[1]
    assertEquals("Failed to release $first", failure.message)
    assertEquals(listOf("Failed to release $second"), failure.suppressed.map { it.message })
    assertEquals(eagerResources, events.released.toSet())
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
    assertEquals(eagerResources, events.released.toSet())
  }

  /**
   * The build sets `resourceAcquisitionConcurrency`, so resources with no dependency path between
   * them overlap. Ten resources take 100ms each, but creation only waits for the longest chain.
   */
  @Test
  fun concurrentAcquisitionOverlapsIndependentResources() = runTest {
    val config = AppConfig(acquireDelay = { 100.milliseconds })

    resourceScope { appGraph(config, EventLog()).bind() }

    // The read-write pool, ingest, batch, then the server.
    assertEquals(400, currentTime)
  }

  @Test
  fun concurrentAcquisitionReleasesDependentsFirst() = runTest {
    val events = EventLog()
    val config = AppConfig(acquireDelay = { 100.milliseconds })

    resourceScope { appGraph(config, events).bind() }

    assertEquals(eagerResources, events.acquired.toSet())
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
  fun concurrentFailureReleasesInFlightAcquisitions() = runTest {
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
      assertFailsWith<IllegalStateException> { resourceScope { appGraph(config, events).bind() } }

    assertEquals("Failed to acquire health-probes", failure.message)
    assertEquals(400, currentTime)
    assertTrue("metrics" in events.acquired)
    assertTrue("batch" !in events.acquired)
    assertTrue("server" !in events.acquired)
    assertEquals(events.acquired.reversed(), events.released)
    assertEquals("Failure", events.exitCaseOf("metrics"))
    assertDependentsReleasedFirst(events)
  }
}
