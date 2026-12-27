// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// WITH_COROUTINES

// A minimal stand-in for Arrow's ResourceScope. Releases run in reverse acquisition order.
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

// Depends on a plain Client and never sees Resource.
@Inject @SingleIn(AppScope::class) class Service(val client: Client)

@DependencyGraph(AppScope::class)
interface AppGraph {
  // Not suspend. The graph acquired every resource before its factory returned.
  val service: Service
  val client: Client

  @Provides
  @SingleIn(AppScope::class)
  fun client(connection: Connection): Resource<Client> = {
    events += "acquire client"
    onRelease { events += "release client" }
    Client(connection)
  }

  @Provides
  @SingleIn(AppScope::class)
  fun connection(): Resource<Connection> = {
    events += "acquire connection"
    onRelease { events += "release connection" }
    Connection()
  }

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val events = mutableListOf<String>()
  val scope = Scope(events)
  val graph = runBlocking { createGraphFactory<AppGraph.Factory>().create(scope) }
  assertEquals(listOf("acquire connection", "acquire client"), events)

  // Reads after creation return the acquired instances and don't acquire again.
  check(graph.client === graph.service.client)
  check(graph.client === graph.client)
  assertEquals(2, events.size)

  scope.close()
  assertEquals(
    listOf("acquire connection", "acquire client", "release client", "release connection"),
    events,
  )
  return "OK"
}
