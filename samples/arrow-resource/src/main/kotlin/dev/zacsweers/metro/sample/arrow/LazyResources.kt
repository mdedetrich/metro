// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.sample.arrow

import arrow.fx.coroutines.ExitCase
import arrow.fx.coroutines.Resource
import arrow.fx.coroutines.allocate
import arrow.fx.coroutines.resource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Owns resources that the graph acquires on first use. This stands in for what Metro would generate
 * for a resource binding that's only requested through `SuspendLazy<T>` or `suspend () -> T`.
 *
 * [appGraph] registers [close] with the graph's scope after eager acquisition. Arrow runs releases
 * in reverse order, so [close] runs before any eager resource is released. Lazy resources only
 * depend on eager ones, so their dependencies are still open when they're released.
 */
@Inject
@SingleIn(AppScope::class)
class LazyResources {
  private val lock = Mutex()
  private var closed = false
  private var inFlight = 0
  private var drained: CompletableDeferred<Unit>? = null
  private val releases = mutableListOf<suspend (ExitCase) -> Unit>()

  /**
   * Acquires [resource] in its own scope and keeps that scope's release until [close]. If
   * acquisition fails partway, whatever the resource had already installed is released before the
   * failure is thrown.
   */
  suspend fun <A> acquire(resource: Resource<A>): A {
    lock.withLock {
      check(!closed) { "The graph is closed, so it can't acquire new resources." }
      inFlight++
    }

    try {
      val allocated = resource.allocateSafely()
      withContext(NonCancellable) { lock.withLock { releases += allocated.second } }
      return allocated.first
    } finally {
      withContext(NonCancellable) { finishAcquisition() }
    }
  }

  /**
   * Stops new acquisitions, waits for running ones, then releases every lazy resource in reverse
   * order. Like Arrow, it runs every release and throws the first failure.
   */
  suspend fun close(exitCase: ExitCase) {
    val waitForInFlight =
      lock.withLock {
        closed = true
        if (inFlight > 0) {
          CompletableDeferred<Unit>().also { drained = it }
        } else {
          null
        }
      }
    waitForInFlight?.await()

    val toRelease = lock.withLock { releases.asReversed().toList().also { releases.clear() } }
    var failure: Throwable? = null
    for (release in toRelease) {
      try {
        release(exitCase)
      } catch (e: Throwable) {
        failure = failure?.apply { addSuppressed(e) } ?: e
      }
    }

    if (failure != null) {
      throw failure
    }
  }

  private suspend fun finishAcquisition() {
    lock.withLock {
      inFlight--
      if (inFlight == 0) {
        drained?.complete(Unit)
      }
    }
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
