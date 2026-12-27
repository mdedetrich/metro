// ENABLE_SUSPEND_PROVIDERS
// WITH_COROUTINES

// Only the graph's module configures the resource type. The library records its provider's alias
// anyway, so the graph still sees a resource binding.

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
// RESOURCE_TYPES: Resource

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
