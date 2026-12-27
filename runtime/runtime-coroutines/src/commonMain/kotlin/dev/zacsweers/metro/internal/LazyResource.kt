// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalMetroCoroutinesApi::class)

package dev.zacsweers.metro.internal

import dev.zacsweers.metro.ExperimentalMetroCoroutinesApi
import dev.zacsweers.metro.ResourceAdapter
import dev.zacsweers.metro.SuspendProvider
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Holds one lazily acquired resource binding.
 *
 * The graph acquires the resource on first use through its [LazyResourceRegistry] and caches the
 * value. Concurrent callers share one acquisition. A failed or cancelled acquisition isn't cached,
 * so the next caller tries again.
 *
 * The graph attaches the registry once it finishes acquiring its eager resources. A request before
 * that fails.
 */
public class LazyResource<S, T>(
  private val name: String,
  resource: SuspendProvider<suspend S.() -> T>,
) : MemoizingSuspendProvider<T, SuspendProvider<suspend S.() -> T>>(resource) {
  @Volatile private var registry: LazyResourceRegistry<S>? = null

  /** Lets this resource acquire through [registry]. The graph calls this once, during creation. */
  public fun attach(registry: LazyResourceRegistry<S>) {
    check(this.registry == null) { "Resource $name already has a registry." }
    this.registry = registry
  }

  override suspend fun invoke(): T = getOrInitialize { provider ->
    val registry =
      checkNotNull(registry) {
        "Resource $name was requested while its graph was still acquiring resources. A lazily " +
          "acquired resource is available once graph creation finishes."
      }
    registry.acquire(name, provider.invoke())
  }
}

/**
 * Owns a graph's lazily acquired resources.
 *
 * The graph registers [close] with its scope after it acquires its eager resources. The scope
 * releases in reverse order, so it closes this registry before it releases any eager resource. A
 * lazy resource can depend on eager ones, so that's the order it needs.
 *
 * [close] waits for acquisitions that are already running, then releases every lazy resource in
 * reverse acquisition order. A resource always finishes acquiring after the lazy resources it
 * awaited, so it's released before them. A request after [close] starts fails instead of acquiring
 * a resource that nothing would release.
 */
public class LazyResourceRegistry<S>(private val adapter: ResourceAdapter<S>) {
  private val lock = Mutex()
  private var isClosed = false
  private var running = 0
  private var idle: CompletableDeferred<Unit>? = null
  private val releases = mutableListOf<suspend (Throwable?) -> Unit>()

  /** Registers [close] with [scope], so the scope closes this registry when it releases. */
  public suspend fun registerWith(scope: S) {
    adapter.onRelease(scope) { failure -> close(failure) }
  }

  /** Acquires [resource] through the adapter and keeps its release until [close]. */
  public suspend fun <T> acquire(name: String, resource: suspend S.() -> T): T {
    lock.withLock {
      check(!isClosed) {
        "Resource $name was requested after its graph started releasing its resources."
      }
      running++
    }

    try {
      val allocated = adapter.allocate(resource)
      // Record the release even if the caller is cancelled now, so close() still runs it.
      withContext(NonCancellable) { lock.withLock { releases += allocated.release } }
      return allocated.value
    } finally {
      withContext(NonCancellable) {
        lock.withLock {
          running--
          if (running == 0) {
            idle?.complete(Unit)
          }
        }
      }
    }
  }

  /**
   * Releases every resource this registry acquired, in reverse order. [failure] is what ended the
   * graph's scope, or null.
   *
   * A release that fails doesn't stop the others. The first failure is rethrown after all of them
   * run, with the later ones suppressed.
   */
  public suspend fun close(failure: Throwable?) {
    val pending = lock.withLock {
      isClosed = true
      if (running > 0) {
        CompletableDeferred<Unit>().also { idle = it }
      } else {
        null
      }
    }
    pending?.await()

    val toRelease = lock.withLock { releases.asReversed().toList().also { releases.clear() } }
    var releaseFailure: Throwable? = null
    for (release in toRelease) {
      try {
        release(failure)
      } catch (error: Throwable) {
        if (releaseFailure == null) {
          releaseFailure = error
        } else {
          releaseFailure.addSuppressed(error)
        }
      }
    }

    releaseFailure?.let { throw it }
  }
}
