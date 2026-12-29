// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.internal

import dev.zacsweers.metro.ExperimentalMetroCoroutinesApi
import dev.zacsweers.metro.SuspendLazy
import dev.zacsweers.metro.SuspendProvider
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Acquires the resources that a binding depends on.
 *
 * The graph calls [acquireAll] when it creates a binding that waits for two or more resources,
 * before it resolves the binding's dependencies. Each provider is the scoped suspend provider of
 * one of those resources, so acquiring it caches the value. The binding's own dependency resolution
 * then reads the cached values.
 */
@ExperimentalMetroCoroutinesApi
public object ResourceAcquisitions {
  /**
   * Requests every provider in [resources] concurrently and returns once all of them finish.
   *
   * A failure cancels the requests still running and propagates. The resource scope already holds
   * the releases of everything that was acquired, so it releases them when it ends.
   */
  public suspend fun acquireAll(vararg resources: SuspendProvider<*>) {
    // An unscoped binding is created on every request, and its resources are acquired after the
    // first one.
    val pending = resources.filterNot { it is SuspendLazy<*> && it.isInitialized() }
    when (pending.size) {
      0 -> {}
      1 -> pending.single()()
      else ->
        coroutineScope {
          for (resource in pending) {
            launch { resource() }
          }
        }
    }
  }

  /** Returns a provider that acquires [resources] with [acquireAll] before each [provider] call. */
  public fun <T> prefetching(
    provider: SuspendProvider<T>,
    vararg resources: SuspendProvider<*>,
  ): SuspendProvider<T> = SuspendProvider {
    acquireAll(*resources)
    provider()
  }
}
