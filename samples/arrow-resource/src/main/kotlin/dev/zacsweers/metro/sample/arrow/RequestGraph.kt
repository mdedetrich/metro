// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.sample.arrow

import arrow.fx.coroutines.Resource
import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.resource
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.GraphExtension
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.SuspendLazy

abstract class RequestScope private constructor()

/**
 * A graph extension that owns resources for one request. Its factory takes the request's own
 * [ResourceScope]. Inside the extension, that binding replaces the app graph's scope, so request
 * resources are released when the request's scope ends. The app graph's resources are acquired into
 * the app's scope and stay open.
 */
@GraphExtension(RequestScope::class)
interface RequestGraph {
  suspend fun session(): RequestSession

  fun auditor(): RequestAuditor

  @GraphExtension.Factory
  fun interface Factory {
    fun create(@Provides scope: ResourceScope): RequestGraph
  }
}

/** Never sees Arrow. The request graph acquires the audit the first time [record] needs it. */
@Inject
class RequestAuditor(private val audit: SuspendLazy<RequestAudit>) {
  suspend fun record(events: EventLog): RequestAudit {
    val audit = audit.await()
    events.record("audit")
    return audit
  }
}

/** Creates the extension for the request's scope. */
fun AppGraph.requestGraph(scope: ResourceScope): RequestGraph = requestGraphFactory.create(scope)

@ContributesTo(RequestScope::class)
interface RequestBindings {
  @Provides
  @SingleIn(RequestScope::class)
  fun session(
    config: AppConfig,
    events: EventLog,
    @ReadWrite database: Database,
    metrics: MetricsRegistry,
  ): Resource<RequestSession> =
    tracked("request-session", config, events) { RequestSession(database, metrics) }

  /**
   * Only requested through `SuspendLazy`, so the request graph acquires it when [RequestAuditor]
   * first awaits it. It's released with the request's scope, before the session.
   */
  @Provides
  @SingleIn(RequestScope::class)
  fun audit(config: AppConfig, events: EventLog, session: RequestSession): Resource<RequestAudit> =
    resource {
      val buffer = tracked("audit-buffer", config, events) { AuditBuffer() }.bind()
      tracked("request-audit", config, events) { RequestAudit(buffer, session) }.bind()
    }
}
