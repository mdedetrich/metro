// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// WITH_COROUTINES

// A dynamic binding container can replace a resource binding with a plain binding of the same
// value type, so tests can swap in a fake without acquiring the real resource.

class Scope

typealias Resource<T> = suspend Scope.() -> T

class Database(val name: String)

@BindingContainer
object DatabaseBindings {
  @Provides
  @SingleIn(AppScope::class)
  fun database(): Resource<Database> = { error("The real database shouldn't be acquired") }
}

@BindingContainer
object FakeDatabaseBindings {
  @Provides @SingleIn(AppScope::class) fun database(): Database = Database("fake")
}

@DependencyGraph(AppScope::class, bindingContainers = [DatabaseBindings::class])
interface AppGraph {
  val database: Database

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val graph = runBlocking {
    createDynamicGraphFactory<AppGraph.Factory>(FakeDatabaseBindings).create(Scope())
  }
  assertEquals("fake", graph.database.name)
  return "OK"
}
