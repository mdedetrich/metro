// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.sample.arrow

import arrow.fx.coroutines.Resource
import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.resource
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.GraphExtension
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.Qualifier
import dev.zacsweers.metro.SingleIn

abstract class RequestScope private constructor()

/**
 * The extension's own [ResourceScope]. The parent's scope is still visible to the extension, so the
 * qualifier keeps request resources from being installed into the app's scope by mistake.
 */
@Qualifier annotation class RequestResources

/**
 * A graph extension that owns resources for one request. It takes its own [ResourceScope] through
 * its factory, so its resources are released when that scope ends. The app graph's resources are
 * already acquired and stay open.
 */
@GraphExtension(RequestScope::class)
interface RequestGraph {
  suspend fun session(): RequestSession

  @GraphExtension.Factory
  fun interface Factory {
    fun create(@Provides @RequestResources scope: ResourceScope): RequestGraph
  }
}

/** Creates the extension inside the scope that binds this resource and acquires its resources. */
fun AppGraph.requestGraph(): Resource<RequestGraph> = resource {
  val graph = requestGraphFactory.create(this)
  graph.session()
  graph
}

@ContributesTo(RequestScope::class)
interface RequestBindings {
  @Provides
  @SingleIn(RequestScope::class)
  suspend fun session(
    @RequestResources scope: ResourceScope,
    config: AppConfig,
    events: EventLog,
    @ReadWrite database: Database,
    metrics: MetricsRegistry,
  ): RequestSession =
    scope.run { tracked("request-session", config, events) { RequestSession(database, metrics) }.bind() }
}
