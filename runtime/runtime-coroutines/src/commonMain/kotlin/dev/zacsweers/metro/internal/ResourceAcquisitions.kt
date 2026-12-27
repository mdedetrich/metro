// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.internal

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Acquires a graph's eager resources concurrently.
 *
 * The graph adds one acquisition for each resource in dependency order, then the resources it waits
 * for. Each acquisition starts once its dependencies finish, and at most [concurrency] run at a
 * time. An acquisition waits for its dependencies before it takes a permit, so the limit can't
 * deadlock.
 *
 * A failure cancels the acquisitions still running and propagates out of [run]. The graph's scope
 * already holds the releases of everything that was acquired, so it releases them when it ends.
 */
public class ResourceAcquisitions(private val concurrency: Int) {
  private val acquisitions = mutableListOf<suspend () -> Unit>()
  private val dependencies = mutableListOf<MutableList<Int>>()

  /** Adds an acquisition. Later [dependsOn] calls apply to it. */
  public fun add(acquire: suspend () -> Unit) {
    acquisitions += acquire
    dependencies += mutableListOf<Int>()
  }

  /** Makes the last added acquisition wait for the one at [index], which was added before it. */
  public fun dependsOn(index: Int) {
    check(index < dependencies.lastIndex) { "Resource acquisition $index isn't added yet." }
    dependencies.last() += index
  }

  /** Runs every acquisition and returns once all of them finish. */
  public suspend fun run() {
    val finished = List(acquisitions.size) { CompletableDeferred<Unit>() }
    val permits = Semaphore(concurrency)
    coroutineScope {
      for ((index, acquire) in acquisitions.withIndex()) {
        launch {
          for (dependency in dependencies[index]) {
            finished[dependency].await()
          }
          permits.withPermit { acquire() }
          finished[index].complete(Unit)
        }
      }
    }
  }
}
