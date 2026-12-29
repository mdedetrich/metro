// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// IGNORE_BACKEND: JS_IR

// Any binding that waits for two or more resources acquires them concurrently when it's created,
// not only resource bindings. That covers unscoped and scoped injected classes and plain providers.

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class Scope

typealias Resource<T> = suspend Scope.() -> T

// Each pair of resources finishes only once both have started, so sequential acquisition would
// time out.
class Rendezvous {
  private val started = AtomicInteger()
  private val bothStarted = CompletableDeferred<Unit>()

  suspend fun arrive() {
    if (started.incrementAndGet() == 2) {
      bothStarted.complete(Unit)
    }
    withTimeout(10_000) { bothStarted.await() }
  }
}

val serverResources = Rendezvous()
val workerResources = Rendezvous()
val gatewayResources = Rendezvous()

class Database(val name: String)

class Cache(val name: String)

@Inject class Server(val database: Database, val cache: Cache)

@Inject @SingleIn(AppScope::class) class Worker(@Named("worker") val database: Database, @Named("worker") val cache: Cache)

class Gateway(val database: Database, val cache: Cache)

@DependencyGraph(AppScope::class)
interface AppGraph {
  suspend fun server(): Server

  suspend fun worker(): Worker

  suspend fun gateway(): Gateway

  @Provides
  @SingleIn(AppScope::class)
  fun provideDatabase(): Resource<Database> = {
    serverResources.arrive()
    Database("server")
  }

  @Provides
  @SingleIn(AppScope::class)
  fun provideCache(): Resource<Cache> = {
    serverResources.arrive()
    Cache("server")
  }

  @Provides
  @SingleIn(AppScope::class)
  @Named("worker")
  fun provideWorkerDatabase(): Resource<Database> = {
    workerResources.arrive()
    Database("worker")
  }

  @Provides
  @SingleIn(AppScope::class)
  @Named("worker")
  fun provideWorkerCache(): Resource<Cache> = {
    workerResources.arrive()
    Cache("worker")
  }

  @Provides
  @SingleIn(AppScope::class)
  @Named("gateway")
  fun provideGatewayDatabase(): Resource<Database> = {
    gatewayResources.arrive()
    Database("gateway")
  }

  @Provides
  @SingleIn(AppScope::class)
  @Named("gateway")
  fun provideGatewayCache(): Resource<Cache> = {
    gatewayResources.arrive()
    Cache("gateway")
  }

  // A plain provider, not a resource.
  @Provides
  fun provideGateway(
    @Named("gateway") database: Database,
    @Named("gateway") cache: Cache,
  ): Gateway = Gateway(database, cache)

  @DependencyGraph.Factory
  fun interface Factory {
    fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val graph = createGraphFactory<AppGraph.Factory>().create(Scope())
  runBlocking {
    // Unscoped, so each request creates a new server from the same resources.
    val server = graph.server()
    check(graph.server() !== server)
    check(graph.server().database === server.database)
    assertEquals("server", server.cache.name)

    val worker = graph.worker()
    check(graph.worker() === worker)
    assertEquals("worker", worker.database.name)

    assertEquals("gateway", graph.gateway().cache.name)
  }
  return "OK"
}
