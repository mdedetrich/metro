// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RESOURCE_ACQUISITION_CONCURRENCY: 2
// RENDER_DIAGNOSTICS_FULL_TEXT
// DESUGARED_PROVIDER_SEVERITY: NONE

class Scope

typealias Resource<T> = suspend Scope.() -> T

class Database

class Cache(val database: Database)

@DependencyGraph(AppScope::class)
interface AppGraph {
  val cache: Cache

  // Reading the cache provider while acquiring makes the database wait for the cache.
  @Provides
  @SingleIn(AppScope::class)
  fun <!METRO_ERROR!>database<!>(cache: Provider<Cache>): Resource<Database> = { Database() }

  @Provides
  @SingleIn(AppScope::class)
  fun cache(database: Database): Resource<Cache> = { Cache(database) }

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): AppGraph
  }
}
