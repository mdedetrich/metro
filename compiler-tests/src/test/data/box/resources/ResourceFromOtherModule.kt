// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// WITH_COROUTINES

// The provider's alias reaches the graph through Metro's metadata for another module.

// MODULE: lib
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

@ContributesTo(AppScope::class)
@BindingContainer
object ConnectionBindings {
  @Provides
  @SingleIn(AppScope::class)
  fun connection(): Resource<Connection> = {
    events += "acquire connection"
    onRelease { events += "release connection" }
    Connection()
  }
}

// MODULE: main(lib)

@DependencyGraph(AppScope::class)
interface AppGraph {
  suspend fun connection(): Connection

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

  runBlocking { check(graph.connection() === graph.connection()) }
  assertEquals(listOf("acquire connection"), events)

  scope.close()
  assertEquals(listOf("acquire connection", "release connection"), events)
  return "OK"
}
