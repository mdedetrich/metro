// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro

/**
 * Connects a resource library to Metro's lazily acquired resource bindings.
 *
 * A resource binding comes from a `@Provides` declaration whose return type is a configured
 * resource type alias, such as Arrow's `Resource<T>`. The alias expands to `suspend S.() -> T`. The
 * graph acquires a resource eagerly by invoking it with the graph's [S] binding, which needs no
 * adapter. A resource that's only requested through `SuspendLazy<T>` or `suspend () -> T` is
 * acquired on first use instead. Its graph uses this adapter for that.
 *
 * Configure an adapter for each resource type alias with the `resourceAdapters` option. The adapter
 * must be an `object`.
 */
@ExperimentalMetroCoroutinesApi
public interface ResourceAdapter<S> {
  /**
   * Acquires [resource] outside any scope and returns its value with the function that releases it.
   *
   * If [resource] fails partway through, this must release whatever it already acquired before it
   * rethrows the failure.
   */
  public suspend fun <T> allocate(resource: suspend S.() -> T): AllocatedResource<T>

  /**
   * Registers [release] with [scope], so it runs when [scope] releases its resources.
   *
   * [release] receives the failure that ended the scope, or null if the scope completed normally.
   */
  public suspend fun onRelease(scope: S, release: suspend (failure: Throwable?) -> Unit)
}

/** A resource acquired by [ResourceAdapter.allocate], with the function that releases it. */
@ExperimentalMetroCoroutinesApi
public class AllocatedResource<out T>(
  /** The acquired value. */
  public val value: T,
  /** Releases [value]. It receives the failure that ended its owner, or null. */
  public val release: suspend (failure: Throwable?) -> Unit,
)
