// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.sample.arrow

import arrow.fx.coroutines.Resource
import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.resource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.Qualifier
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.SuspendLazy
import dev.zacsweers.metro.createGraphFactory

@Qualifier annotation class ReadWrite

@Qualifier annotation class ReadOnly

/**
 * Each provider below returns an Arrow [Resource], so it binds the resource's value. The graph
 * takes the caller's [ResourceScope] and binds every eager resource into it before its factory
 * returns. Metro acquires dependencies before their dependents, so Arrow releases dependents first.
 *
 * The accessors don't suspend, because the graph already acquired what they return.
 */
@DependencyGraph(AppScope::class)
interface AppGraph {
  val server: Server

  /** Not reachable from [server]. The graph still acquires it during creation. */
  val reportExporter: ReportExporter

  val metrics: MetricsRegistry

  val requestGraphFactory: RequestGraph.Factory

  fun reportJob(): ReportJob

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(
      @Provides scope: ResourceScope,
      @Provides config: AppConfig,
      @Provides events: EventLog,
    ): AppGraph
  }
}

/**
 * Creates the graph inside the scope that binds this resource. If a resource fails to acquire,
 * creation fails and the scope releases the ones acquired before it.
 */
fun appGraph(config: AppConfig, events: EventLog): Resource<AppGraph> = {
  createGraphFactory<AppGraph.Factory>().create(this, config, events)
}

@ContributesTo(AppScope::class)
interface DatabaseBindings {
  @Provides
  @SingleIn(AppScope::class)
  @ReadWrite
  fun readWritePool(config: AppConfig, events: EventLog): Resource<ConnectionPool> =
    tracked("pool:read-write", config, events) { ConnectionPool("read-write") }

  @Provides
  @SingleIn(AppScope::class)
  @ReadOnly
  fun readOnlyPool(config: AppConfig, events: EventLog): Resource<ConnectionPool> =
    tracked("pool:read-only", config, events) { ConnectionPool("read-only") }

  // A plain binding with nothing to release.
  @Provides
  @SingleIn(AppScope::class)
  @ReadWrite
  fun readWriteDatabase(@ReadWrite pool: ConnectionPool): Database = Database(pool)

  @Provides
  @SingleIn(AppScope::class)
  @ReadOnly
  fun readOnlyDatabase(@ReadOnly pool: ConnectionPool): Database = Database(pool)
}

@ContributesTo(AppScope::class)
interface ObservabilityBindings {
  @Provides
  @SingleIn(AppScope::class)
  fun metrics(
    config: AppConfig,
    events: EventLog,
    @ReadWrite readWrite: ConnectionPool,
    @ReadOnly readOnly: ConnectionPool,
  ): Resource<MetricsRegistry> =
    tracked("metrics", config, events) { MetricsRegistry(listOf(readWrite, readOnly)) }

  @Provides
  @SingleIn(AppScope::class)
  fun healthCheckDispatcher(config: AppConfig, events: EventLog): Resource<HealthCheckDispatcher> =
    tracked("health-dispatcher", config, events) { HealthCheckDispatcher() }

  @Provides
  @SingleIn(AppScope::class)
  fun healthProbes(
    config: AppConfig,
    events: EventLog,
    dispatcher: HealthCheckDispatcher,
    @ReadOnly database: Database,
  ): Resource<HealthProbes> =
    tracked("health-probes", config, events) { HealthProbes(dispatcher, database) }
}

@ContributesTo(AppScope::class)
interface WorkerBindings {
  @Provides
  @SingleIn(AppScope::class)
  fun objectStore(config: AppConfig, events: EventLog): Resource<ObjectStoreClient> =
    tracked("object-store", config, events) { ObjectStoreClient() }

  @Provides
  @SingleIn(AppScope::class)
  fun ingest(
    config: AppConfig,
    events: EventLog,
    @ReadWrite database: Database,
    objectStore: ObjectStoreClient,
  ): Resource<IngestService> =
    tracked("ingest", config, events) { IngestService(database, objectStore) }

  @Provides
  @SingleIn(AppScope::class)
  fun batch(
    config: AppConfig,
    events: EventLog,
    @ReadWrite database: Database,
    ingest: IngestService,
  ): Resource<BatchService> = tracked("batch", config, events) { BatchService(database, ingest) }

  @Provides
  @SingleIn(AppScope::class)
  fun reportExporter(
    config: AppConfig,
    events: EventLog,
    objectStore: ObjectStoreClient,
  ): Resource<ReportExporter> =
    tracked("report-exporter", config, events) { ReportExporter(objectStore) }
}

/** Never sees Arrow. The graph acquires the client the first time [run] needs it. */
@Inject
class ReportJob(private val client: SuspendLazy<ReportClient>) {
  suspend fun run(events: EventLog): ReportClient {
    val client = client.await()
    events.record("report")
    return client
  }
}

@ContributesTo(AppScope::class)
interface LazyBindings {
  /**
   * Only requested through `SuspendLazy`, so the graph acquires it on first use with
   * [ArrowResourceAdapter]. The graph still owns it and releases it before its eager resources.
   */
  @Provides
  @SingleIn(AppScope::class)
  fun reportClient(
    config: AppConfig,
    events: EventLog,
    objectStore: ObjectStoreClient,
  ): Resource<ReportClient> = resource {
    val connection = tracked("report-connection", config, events) { ReportConnection() }.bind()
    tracked("report-client", config, events) { ReportClient(connection, objectStore) }.bind()
  }
}

@ContributesTo(AppScope::class)
interface ServerBindings {
  /** Acquired last because it depends on everything, so it's released first. */
  @Provides
  @SingleIn(AppScope::class)
  fun server(
    config: AppConfig,
    events: EventLog,
    batch: BatchService,
    probes: HealthProbes,
    metrics: MetricsRegistry,
  ): Resource<Server> = tracked("server", config, events) { Server(batch, probes, metrics) }
}
