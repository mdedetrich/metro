// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.sample.arrow

import arrow.fx.coroutines.ExitCase
import arrow.fx.coroutines.Resource
import arrow.fx.coroutines.resource
import kotlin.time.Duration
import kotlinx.coroutines.delay

/**
 * Fake infrastructure for the sample. Each type stands in for something a server owns and must
 * release, like a connection pool or a worker. Every acquire and release is written to [EventLog]
 * so tests can check the order.
 */
class AppConfig(
  /** The name of a resource whose acquisition throws. Tests use it to check rollback. */
  val failOnAcquire: String? = null,
  /** How long each resource takes to acquire. Tests use it to check that acquisitions overlap. */
  val acquireDelay: (name: String) -> Duration = { Duration.ZERO },
  /** The names of resources whose release throws. Tests use it to check that the rest still run. */
  val failOnRelease: Set<String> = emptySet(),
)

class EventLog {
  private val lock = Any()
  private val events = mutableListOf<String>()

  fun record(event: String) {
    synchronized(lock) { events += event }
  }

  val entries: List<String>
    get() = synchronized(lock) { events.toList() }

  val acquired: List<String>
    get() = entries.filter { it.startsWith("acquire ") }.map { it.removePrefix("acquire ") }

  val released: List<String>
    get() =
      entries
        .filter { it.startsWith("release ") }
        .map { it.substringAfter("release ").substringBefore(" (") }

  fun exitCaseOf(name: String): String? =
    entries.firstOrNull { it.startsWith("release $name (") }?.substringAfter("(")?.removeSuffix(")")
}

/**
 * Builds an Arrow [Resource] that logs its acquire and release. This is the shape a real library
 * would hand out, so the graph's providers only need to `bind()` it.
 */
fun <A> tracked(
  name: String,
  config: AppConfig,
  events: EventLog,
  acquire: suspend () -> A,
): Resource<A> =
  resource(
    {
      if (config.failOnAcquire == name) {
        error("Failed to acquire $name")
      }

      delay(config.acquireDelay(name))
      val value = acquire()
      events.record("acquire $name")
      value
    },
  ) { _, exitCase ->
    events.record("release $name (${exitCase.label()})")

    if (name in config.failOnRelease) {
      error("Failed to release $name")
    }
  }

private fun ExitCase.label(): String =
  when (this) {
    ExitCase.Completed -> "Completed"
    is ExitCase.Cancelled -> "Cancelled"
    is ExitCase.Failure -> "Failure"
  }

class ConnectionPool(val name: String)

class Database(val pool: ConnectionPool)

class MetricsRegistry(val pools: List<ConnectionPool>)

class ObjectStoreClient

class HealthCheckDispatcher

class HealthProbes(val dispatcher: HealthCheckDispatcher, val database: Database)

/** A background worker that has to stop before the pools it uses are disposed. */
class IngestService(val database: Database, val objectStore: ObjectStoreClient)

/** Calls into [IngestService], so it has to stop first. */
class BatchService(val database: Database, val ingest: IngestService)

/** Only reachable through its own accessor. */
class ReportExporter(val objectStore: ObjectStoreClient)

/**
 * Opened before [ReportClient] so a failure while creating the client has something to roll back.
 */
class ReportConnection

/** Expensive and rarely used, so the graph only acquires it on first use. */
class ReportClient(val connection: ReportConnection, val objectStore: ObjectStoreClient)

/** Lives for one request and uses resources owned by the app graph. */
class RequestSession(val database: Database, val metrics: MetricsRegistry)

/**
 * Holds audit entries for one request. Opened before [RequestAudit] so a failure has something to
 * roll back.
 */
class AuditBuffer

/** Only some requests write an audit, so the request graph acquires it on first use. */
class RequestAudit(val buffer: AuditBuffer, val session: RequestSession)

class Server(
  val batch: BatchService,
  val probes: HealthProbes,
  val metrics: MetricsRegistry,
) {
  fun run(events: EventLog) {
    events.record("serve")
  }
}
