// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// WITH_COROUTINES

// A failed acquisition fails the request. The scope still holds the releases of the resources that
// were acquired before the failure.

class Scope(val events: MutableList<String>) {
  private val releases = mutableListOf<() -> Unit>()

  fun onRelease(release: () -> Unit) {
    releases += release
  }

  fun close() {
    releases.asReversed().forEach { it() }
  }
}

typealias Resource<T> = suspend Scope.() -> T

class Connection

class Client(val connection: Connection)

@DependencyGraph(AppScope::class)
interface AppGraph {
  suspend fun client(): Client

  @Provides
  @SingleIn(AppScope::class)
  fun connection(): Resource<Connection> = {
    events += "acquire connection"
    onRelease { events += "release connection" }
    Connection()
  }

  @Provides
  @SingleIn(AppScope::class)
  fun client(connection: Connection): Resource<Client> = {
    events += "acquire client"
    error("client failed")
  }

  @DependencyGraph.Factory
  fun interface Factory {
    fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val events = mutableListOf<String>()
  val scope = Scope(events)
  val graph = createGraphFactory<AppGraph.Factory>().create(scope)
  val failure = runCatching { runBlocking { graph.client() } }
  assertEquals("client failed", failure.exceptionOrNull()?.message)

  // The scope's owner releases what the graph acquired before the failure.
  scope.close()
  assertEquals(listOf("acquire connection", "acquire client", "release connection"), events)
  return "OK"
}
