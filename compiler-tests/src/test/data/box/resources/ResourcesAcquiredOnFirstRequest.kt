// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// WITH_COROUTINES

// Creating the graph acquires nothing. The first request acquires a resource and the resources it
// depends on, in dependency order. Later requests reuse it, and the scope releases dependents
// first.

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
  // Acquiring the client suspends, so these accessors suspend too.
  suspend fun service(): Service

  suspend fun client(): Client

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
    fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val events = mutableListOf<String>()
  val scope = Scope(events)
  val graph = createGraphFactory<AppGraph.Factory>().create(scope)
  assertEquals(emptyList<String>(), events)

  runBlocking {
    val service = graph.service()
    assertEquals(listOf("acquire connection", "acquire client"), events)

    // Later requests return the acquired instances and don't acquire again.
    check(graph.client() === service.client)
    check(graph.client() === graph.client())
  }
  assertEquals(2, events.size)

  scope.close()
  assertEquals(
    listOf("acquire connection", "acquire client", "release client", "release connection"),
    events,
  )
  return "OK"
}
