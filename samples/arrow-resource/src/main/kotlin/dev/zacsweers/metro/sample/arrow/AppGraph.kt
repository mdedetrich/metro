// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.sample.arrow

import arrow.fx.coroutines.Resource
import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.parMap
import arrow.fx.coroutines.resource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.Qualifier
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.SuspendLazy
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.createGraphFactory

@Qualifier annotation class ReadWrite

@Qualifier annotation class ReadOnly

/**
 * The graph takes the caller's [ResourceScope] as an input. Each resource provider binds an Arrow
 * [Resource] into that scope. Metro creates dependencies before their dependents, so Arrow's
 * reverse-install release order matches the dependency graph without a hand-written list.
 */
@DependencyGraph(AppScope::class)
interface AppGraph {
  suspend fun server(): Server

  suspend fun reportExporter(): ReportExporter

  // One accessor for each resource the server needs, so parallel acquisition can start each one in
  // its own coroutine.
  @ReadWrite suspend fun readWritePoolResource(): ConnectionPool

  @ReadOnly suspend fun readOnlyPoolResource(): ConnectionPool

  suspend fun metricsResource(): MetricsRegistry

  suspend fun healthCheckDispatcherResource(): HealthCheckDispatcher

  suspend fun healthProbesResource(): HealthProbes

  suspend fun objectStoreResource(): ObjectStoreClient

  suspend fun ingestResource(): IngestService

  suspend fun batchResource(): BatchService

  val requestGraphFactory: RequestGraph.Factory

  val lazyResources: LazyResources

  fun reportJob(): ReportJob

  @DependencyGraph.Factory
  fun interface Factory {
    fun create(
      @Provides scope: ResourceScope,
      @Provides config: AppConfig,
      @Provides events: EventLog,
    ): AppGraph
  }
}

/** How [appGraph] acquires the server's resources before returning the graph. */
sealed interface Acquisition {
  /** Requests the server, which acquires its resources one at a time in dependency order. */
  data object Sequential : Acquisition

  /**
   * Starts every resource in its own coroutine with Arrow's `parMap`, at most [concurrency] at a
   * time. Scoped bindings are single-flight, so a resource that another coroutine is already
   * acquiring is awaited. A resource that nobody has started yet is acquired by whoever requests it
   * first.
   */
  data class Parallel(val concurrency: Int = Int.MAX_VALUE) : Acquisition
}

/**
 * Creates the graph inside the scope that binds this resource. It acquires every resource the server
 * needs before returning, while the scope is open, so a failed acquisition rolls back the ones
 * before it.
 */
fun appGraph(
  config: AppConfig,
  events: EventLog,
  acquisition: Acquisition = Acquisition.Sequential,
): Resource<AppGraph> = resource {
  val graph = createGraphFactory<AppGraph.Factory>().create(this, config, events)

  when (acquisition) {
    Acquisition.Sequential -> {
      graph.server()
    }

    is Acquisition.Parallel -> {
      val acquisitions: List<suspend () -> Any> =
        listOf(
          graph::server,
          graph::batchResource,
          graph::ingestResource,
          graph::objectStoreResource,
          graph::healthProbesResource,
          graph::healthCheckDispatcherResource,
          graph::metricsResource,
          graph::readOnlyPoolResource,
          graph::readWritePoolResource,
        )
      acquisitions.parMap(concurrency = acquisition.concurrency) { it() }
    }
  }

  // Registered last, so Arrow runs it first: lazy resources are released before eager ones.
  onRelease { exitCase -> graph.lazyResources.close(exitCase) }

  graph
}

@ContributesTo(AppScope::class)
interface DatabaseBindings {
  @Provides
  @SingleIn(AppScope::class)
  @ReadWrite
  suspend fun readWritePool(scope: ResourceScope, config: AppConfig, events: EventLog): ConnectionPool =
    scope.run { tracked("pool:read-write", config, events) { ConnectionPool("read-write") }.bind() }

  @Provides
  @SingleIn(AppScope::class)
  @ReadOnly
  suspend fun readOnlyPool(scope: ResourceScope, config: AppConfig, events: EventLog): ConnectionPool =
    scope.run { tracked("pool:read-only", config, events) { ConnectionPool("read-only") }.bind() }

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
  suspend fun metrics(
    scope: ResourceScope,
    config: AppConfig,
    events: EventLog,
    @ReadWrite readWrite: ConnectionPool,
    @ReadOnly readOnly: ConnectionPool,
  ): MetricsRegistry =
    scope.run { tracked("metrics", config, events) { MetricsRegistry(listOf(readWrite, readOnly)) }.bind() }

  @Provides
  @SingleIn(AppScope::class)
  suspend fun healthCheckDispatcher(
    scope: ResourceScope,
    config: AppConfig,
    events: EventLog,
  ): HealthCheckDispatcher =
    scope.run { tracked("health-dispatcher", config, events) { HealthCheckDispatcher() }.bind() }

  @Provides
  @SingleIn(AppScope::class)
  suspend fun healthProbes(
    scope: ResourceScope,
    config: AppConfig,
    events: EventLog,
    dispatcher: HealthCheckDispatcher,
    @ReadOnly database: Database,
  ): HealthProbes =
    scope.run { tracked("health-probes", config, events) { HealthProbes(dispatcher, database) }.bind() }
}

@ContributesTo(AppScope::class)
interface WorkerBindings {
  @Provides
  @SingleIn(AppScope::class)
  suspend fun objectStore(scope: ResourceScope, config: AppConfig, events: EventLog): ObjectStoreClient =
    scope.run { tracked("object-store", config, events) { ObjectStoreClient() }.bind() }

  @Provides
  @SingleIn(AppScope::class)
  suspend fun ingest(
    scope: ResourceScope,
    config: AppConfig,
    events: EventLog,
    @ReadWrite database: Database,
    objectStore: ObjectStoreClient,
  ): IngestService =
    scope.run { tracked("ingest", config, events) { IngestService(database, objectStore) }.bind() }

  @Provides
  @SingleIn(AppScope::class)
  suspend fun batch(
    scope: ResourceScope,
    config: AppConfig,
    events: EventLog,
    @ReadWrite database: Database,
    ingest: IngestService,
  ): BatchService =
    scope.run { tracked("batch", config, events) { BatchService(database, ingest) }.bind() }

  @Provides
  @SingleIn(AppScope::class)
  suspend fun reportExporter(
    scope: ResourceScope,
    config: AppConfig,
    events: EventLog,
    objectStore: ObjectStoreClient,
  ): ReportExporter =
    scope.run { tracked("report-exporter", config, events) { ReportExporter(objectStore) }.bind() }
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
   * Only requested through `SuspendLazy`, so it's acquired on first use. Under the proposal this
   * would be a plain `Resource<ReportClient>` provider and Metro would call [LazyResources] itself.
   */
  @Provides
  @SingleIn(AppScope::class)
  suspend fun reportClient(
    lazyResources: LazyResources,
    config: AppConfig,
    events: EventLog,
    objectStore: ObjectStoreClient,
  ): ReportClient =
    lazyResources.acquire(
      resource {
        val connection = tracked("report-connection", config, events) { ReportConnection() }.bind()
        tracked("report-client", config, events) { ReportClient(connection, objectStore) }.bind()
      }
    )
}

@ContributesTo(AppScope::class)
interface ServerBindings {
  /** Acquired last because it depends on everything, so it's released first. */
  @Provides
  @SingleIn(AppScope::class)
  suspend fun server(
    scope: ResourceScope,
    config: AppConfig,
    events: EventLog,
    batch: BatchService,
    probes: HealthProbes,
    metrics: MetricsRegistry,
  ): Server = scope.run { tracked("server", config, events) { Server(batch, probes, metrics) }.bind() }
}
