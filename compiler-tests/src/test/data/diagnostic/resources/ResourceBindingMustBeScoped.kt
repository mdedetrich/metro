// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RENDER_DIAGNOSTICS_FULL_TEXT

class Scope

typealias Resource<T> = suspend Scope.() -> T

class Connection

@DependencyGraph(AppScope::class)
interface AppGraph {
  suspend fun connection(): Connection

  @Provides fun <!METRO_ERROR!>provideConnection<!>(): Resource<Connection> = { Connection() }

  @DependencyGraph.Factory
  fun interface Factory {
    fun create(@Provides scope: Scope): AppGraph
  }
}
