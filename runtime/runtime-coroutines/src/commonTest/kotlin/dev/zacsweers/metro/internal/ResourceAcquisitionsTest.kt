// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.internal

import dev.zacsweers.metro.ExperimentalMetroCoroutinesApi
import dev.zacsweers.metro.SuspendProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalMetroCoroutinesApi::class)
class ResourceAcquisitionsTest {
  @Test
  fun `acquires every resource concurrently`() = runTest {
    val first = CompletableDeferred<Unit>()
    val second = CompletableDeferred<Unit>()

    // Each one waits for the other to start, so sequential acquisition would never finish.
    ResourceAcquisitions.acquireAll(
      SuspendProvider {
        first.complete(Unit)
        second.await()
      },
      SuspendProvider {
        second.complete(Unit)
        first.await()
      },
    )

    assertTrue(first.isCompleted && second.isCompleted)
  }

  @Test
  fun `a failure cancels the acquisitions still running`() = runTest {
    val cancelled = CompletableDeferred<Unit>()
    val started = CompletableDeferred<Unit>()

    val failure =
      assertFailsWith<IllegalStateException> {
        ResourceAcquisitions.acquireAll(
          SuspendProvider {
            try {
              started.complete(Unit)
              awaitCancellation()
            } finally {
              cancelled.complete(Unit)
            }
          },
          SuspendProvider {
            started.await()
            error("acquisition failed")
          },
        )
      }

    assertEquals("acquisition failed", failure.message)
    assertTrue(cancelled.isCompleted)
  }

  @Test
  fun `skips resources that are already acquired`() = runTest {
    var calls = 0
    val acquired = SuspendDoubleCheck.provider(SuspendProvider { calls++ })
    acquired()

    ResourceAcquisitions.acquireAll(acquired, acquired)

    assertEquals(1, calls)
  }

  @Test
  fun `prefetching acquires resources before each call`() = runTest {
    val events = mutableListOf<String>()
    val provider =
      ResourceAcquisitions.prefetching(
        SuspendProvider { events += "create" },
        SuspendProvider { events += "acquire" },
      )

    provider()

    assertEquals(listOf("acquire", "create"), events)
  }
}
