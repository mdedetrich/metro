// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RESOURCE_ADAPTERS: Resource=NotAnAdapter
// RENDER_DIAGNOSTICS_FULL_TEXT

// A configured adapter that doesn't implement ResourceAdapter is an error.

class Scope

typealias Resource<T> = suspend Scope.() -> T

object NotAnAdapter

class ReportClient

@DependencyGraph(AppScope::class)
interface AppGraph {
  val reportClient: SuspendLazy<ReportClient>

  @Provides
  @SingleIn(AppScope::class)
  fun <!METRO_ERROR!>reportClient<!>(): Resource<ReportClient> = { ReportClient() }

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): AppGraph
  }
}
