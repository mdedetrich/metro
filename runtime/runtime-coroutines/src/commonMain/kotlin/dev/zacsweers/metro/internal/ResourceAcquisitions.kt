// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.internal

import dev.zacsweers.metro.ExperimentalMetroCoroutinesApi
import dev.zacsweers.metro.SuspendProvider
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Acquires the resources that a resource binding depends on.
 *
 * The graph calls [acquireAll] when a resource binding is first requested, before it resolves the
 * binding's dependencies. Each provider is the scoped suspend provider of one of those resources,
 * so acquiring it caches the value. The binding's own dependency resolution then reads the cached
 * values.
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
    coroutineScope {
      for (resource in resources) {
        launch { resource() }
      }
    }
  }
}
