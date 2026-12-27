// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RENDER_DIAGNOSTICS_FULL_TEXT

class Scope

typealias Resource<T> = suspend Scope.() -> T

class Connection

@DependencyGraph(AppScope::class)
interface AppGraph {
  val connection: Connection

  @Provides @SingleIn(AppScope::class) fun connection(): Resource<Connection> = { Connection() }

  @DependencyGraph.Factory
  fun interface Factory {
    fun <!METRO_ERROR!>create<!>(@Provides scope: Scope): AppGraph
  }
}
