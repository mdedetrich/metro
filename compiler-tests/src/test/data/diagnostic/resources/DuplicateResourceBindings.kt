// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RENDER_IR_DIAGNOSTICS_FULL_TEXT

// Two resource providers for the same type are a duplicate binding, like any other two providers.

class Scope

typealias Resource<T> = suspend Scope.() -> T

class Database

@BindingContainer
object PrimaryDatabaseBindings {
  @Provides @SingleIn(AppScope::class) fun database(): Resource<Database> = { Database() }
}

@BindingContainer
object ReplicaDatabaseBindings {
  @Provides @SingleIn(AppScope::class) fun database(): Resource<Database> = { Database() }
}

@DependencyGraph(
  AppScope::class,
  bindingContainers = [PrimaryDatabaseBindings::class, ReplicaDatabaseBindings::class],
)
interface <!DUPLICATE_BINDING!>AppGraph<!> {
  suspend fun database(): Database

  @DependencyGraph.Factory
  fun interface Factory {
    fun create(@Provides scope: Scope): AppGraph
  }
}
