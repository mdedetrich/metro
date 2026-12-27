// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.internal

import dev.zacsweers.metro.Provider
import kotlin.concurrent.Volatile

private val UNACQUIRED = Any()

/**
 * Holds the value of one resource binding.
 *
 * The graph acquires each resource during creation and stores it here with [set]. Everything that
 * depends on the resource reads it afterwards through [invoke], so those reads don't suspend.
 */
public class ResourceSlot<T>(private val name: String) : Provider<T> {
  @Volatile private var value: Any? = UNACQUIRED

  /** Stores the acquired value. The graph calls this once, while it's being created. */
  public fun set(value: T) {
    check(this.value === UNACQUIRED) { "Resource $name was already acquired." }
    this.value = value
  }

  override fun invoke(): T {
    val current = value
    check(current !== UNACQUIRED) {
      "Resource $name was requested before the graph acquired it. This usually means a " +
        "resource binding depends on itself through a deferred request."
    }
    @Suppress("UNCHECKED_CAST")
    return current as T
  }

  override fun toString(): String =
    if (value === UNACQUIRED) {
      "ResourceSlot($name=<not acquired>)"
    } else {
      "ResourceSlot($name=$value)"
    }
}
