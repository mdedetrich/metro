// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// WITH_COROUTINES

// A resource provider can depend on a suspend binding because the graph acquires it in a suspend
// context. Reading the resource afterwards still doesn't suspend.

class Scope

typealias Resource<T> = suspend Scope.() -> T

class Config(val url: String)

class Client(val config: Config)

@Inject class Service(val client: Client)

@DependencyGraph(AppScope::class)
interface AppGraph {
  val service: Service

  @Provides @SingleIn(AppScope::class) suspend fun config(): Config = Config("db://local")

  @Provides
  @SingleIn(AppScope::class)
  fun client(config: Config): Resource<Client> = { Client(config) }

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val graph = runBlocking { createGraphFactory<AppGraph.Factory>().create(Scope()) }
  assertEquals("db://local", graph.service.client.config.url)
  return "OK"
}
