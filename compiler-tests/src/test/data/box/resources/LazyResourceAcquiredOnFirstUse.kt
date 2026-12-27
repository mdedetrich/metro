// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RESOURCE_ADAPTERS: Resource=FakeAdapter
// WITH_COROUTINES

// A resource that's only requested through SuspendLazy or SuspendProvider is acquired on first use.
// The scope releases it before the eager resource it depends on.

// A minimal stand-in for Arrow's ResourceScope. Releases run in reverse registration order.
class Scope {
  private val releases = mutableListOf<suspend (Throwable?) -> Unit>()

  fun onRelease(release: suspend (Throwable?) -> Unit) {
    releases += release
  }

  suspend fun close(failure: Throwable? = null) {
    val pending = releases.asReversed().toList()
    releases.clear()
    for (release in pending) {
      release(failure)
    }
  }
}

typealias Resource<T> = suspend Scope.() -> T

val events = mutableListOf<String>()

// Acquires a resource in its own scope, like Arrow's allocate, and releases that scope on failure.
object FakeAdapter : ResourceAdapter<Scope> {
  override suspend fun <T> allocate(resource: suspend Scope.() -> T): AllocatedResource<T> {
    val scope = Scope()
    val value =
      try {
        scope.resource()
      } catch (failure: Throwable) {
        scope.close(failure)
        throw failure
      }
    return AllocatedResource(value) { failure -> scope.close(failure) }
  }

  override suspend fun onRelease(scope: Scope, release: suspend (failure: Throwable?) -> Unit) {
    scope.onRelease(release)
  }
}

class Connection

class ReportClient(val connection: Connection)

@DependencyGraph(AppScope::class)
interface AppGraph {
  val connection: Connection
  val reportClient: SuspendLazy<ReportClient>
  val reportClientProvider: SuspendProvider<ReportClient>

  @Provides
  @SingleIn(AppScope::class)
  fun connection(): Resource<Connection> = {
    events += "acquire connection"
    onRelease { events += "release connection" }
    Connection()
  }

  @Provides
  @SingleIn(AppScope::class)
  fun reportClient(connection: Connection): Resource<ReportClient> = {
    events += "acquire report client"
    onRelease { events += "release report client" }
    ReportClient(connection)
  }

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val scope = Scope()
  val graph = runBlocking { createGraphFactory<AppGraph.Factory>().create(scope) }
  assertEquals(listOf("acquire connection"), events)
  assertFalse(graph.reportClient.isInitialized())

  val first = runBlocking { graph.reportClient.await() }
  val second = runBlocking { graph.reportClientProvider() }
  check(first === second)
  check(first.connection === graph.connection)
  assertEquals(listOf("acquire connection", "acquire report client"), events)

  runBlocking { scope.close() }
  assertEquals(
    listOf(
      "acquire connection",
      "acquire report client",
      "release report client",
      "release connection",
    ),
    events,
  )
  return "OK"
}
