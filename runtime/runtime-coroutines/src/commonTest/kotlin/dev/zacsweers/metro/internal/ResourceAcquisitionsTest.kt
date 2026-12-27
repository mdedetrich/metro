// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class ResourceAcquisitionsTest {
  @Test
  fun `independent acquisitions run together and dependents wait`() = runTest {
    val events = mutableListOf<String>()
    val acquisitions = ResourceAcquisitions(concurrency = 4)
    acquisitions.add {
      delay(100)
      events += "database"
    }
    acquisitions.add {
      delay(100)
      events += "cache"
    }
    acquisitions.add { events += "server" }
    acquisitions.dependsOn(0)
    acquisitions.dependsOn(1)

    acquisitions.run()

    assertEquals(100, currentTime)
    assertEquals("server", events.last())
  }

  @Test
  fun `concurrency limits how many run at once`() = runTest {
    val acquisitions = ResourceAcquisitions(concurrency = 2)
    repeat(4) { acquisitions.add { delay(100) } }

    acquisitions.run()

    assertEquals(200, currentTime)
  }

  @Test
  fun `a waiting acquisition doesn't hold a permit`() = runTest {
    val acquisitions = ResourceAcquisitions(concurrency = 1)
    val events = mutableListOf<String>()
    acquisitions.add {
      delay(100)
      events += "first"
    }
    // Waits for the first without taking the only permit, so the third goes ahead of it.
    acquisitions.add { events += "second" }
    acquisitions.dependsOn(0)
    acquisitions.add { events += "third" }

    acquisitions.run()

    assertEquals(listOf("first", "third", "second"), events)
  }

  @Test
  fun `a failure cancels the rest and propagates`() = runTest {
    val cancelled = CompletableDeferred<Unit>()
    val acquisitions = ResourceAcquisitions(concurrency = 4)
    acquisitions.add {
      try {
        awaitCancellation()
      } finally {
        cancelled.complete(Unit)
      }
    }
    acquisitions.add {
      delay(10)
      error("broken")
    }

    val failure = assertFailsWith<IllegalStateException> { acquisitions.run() }
    assertEquals("broken", failure.message)
    assertTrue(cancelled.isCompleted)
  }

  @Test
  fun `depending on a later acquisition fails`() {
    val acquisitions = ResourceAcquisitions(concurrency = 2)
    acquisitions.add {}
    assertFailsWith<IllegalStateException> { acquisitions.dependsOn(0) }
  }
}
