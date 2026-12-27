// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RENDER_DIAGNOSTICS_FULL_TEXT

class Scope

typealias Resource<T> = suspend Scope.() -> T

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
