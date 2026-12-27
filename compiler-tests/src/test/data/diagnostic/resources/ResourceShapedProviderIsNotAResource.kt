// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RUN_PIPELINE_TILL: FIR2IR
// RENDER_IR_DIAGNOSTICS_FULL_TEXT

// A provider declared with the expanded function type binds that function type, not the value.
// The missing binding points at it.

class Scope

typealias Resource<T> = suspend Scope.() -> T

class Database

@DependencyGraph(AppScope::class)
interface AppGraph {
  val <!MISSING_BINDING!>database<!>: Database

  @Provides
  @SingleIn(AppScope::class)
  fun database(): suspend Scope.() -> Database = { Database() }

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): AppGraph
  }
}
