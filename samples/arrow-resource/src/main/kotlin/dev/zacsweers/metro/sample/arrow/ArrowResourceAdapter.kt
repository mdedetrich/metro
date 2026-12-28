// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.sample.arrow

import arrow.fx.coroutines.ExitCase
import arrow.fx.coroutines.Resource
import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.allocate
import arrow.fx.coroutines.resource
import dev.zacsweers.metro.AllocatedResource
import dev.zacsweers.metro.ResourceAdapter
import kotlinx.coroutines.DelicateCoroutinesApi

/**
 * Lets Metro acquire Arrow resources on first use. The `resourceAdapters` option in this sample's
 * build file points Arrow's `Resource` alias at this object.
 *
 * Eager resources don't need it. The graph binds those into its own [ResourceScope].
 */
object ArrowResourceAdapter : ResourceAdapter<ResourceScope> {
  override suspend fun <T> allocate(resource: suspend ResourceScope.() -> T): AllocatedResource<T> {
    val allocated = resource.allocateSafely()
    val release = allocated.second

    return AllocatedResource(allocated.first) { failure -> release(failure.toExitCase()) }
  }

  override suspend fun onRelease(
    scope: ResourceScope,
    release: suspend (failure: Throwable?) -> Unit,
  ) {
    scope.onRelease { exitCase -> release(exitCase.failureOrNull()) }
  }
}

/**
 * Like Arrow's `allocate`, but releases what was already installed if acquisition fails partway.
 * Arrow's `allocate` drops those releases, so this follows what `resourceScope` does instead. It
 * allocates `resource { this }`, which can't fail and hands back Arrow's own scope, then binds the
 * resource in that scope.
 */
@OptIn(DelicateCoroutinesApi::class)
internal suspend fun <A> Resource<A>.allocateSafely(): Pair<A, suspend (ExitCase) -> Unit> {
  val allocated = resource { this }.allocate()
  val scope = allocated.first
  val release = allocated.second

  val value =
    try {
      with(scope) { bind() }
    } catch (e: Throwable) {
      // Arrow's release rethrows the failure with any release failures attached as suppressed.
      release(ExitCase.ExitCase(e))
      throw e
    }

  return value to release
}

private fun Throwable?.toExitCase(): ExitCase =
  if (this == null) {
    ExitCase.Completed
  } else {
    ExitCase.ExitCase(this)
  }

private fun ExitCase.failureOrNull(): Throwable? =
  when (this) {
    ExitCase.Completed -> null
    is ExitCase.Cancelled -> exception
    is ExitCase.Failure -> failure
  }
