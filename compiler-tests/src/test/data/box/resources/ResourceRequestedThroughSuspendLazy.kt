// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// WITH_COROUTINES

// A class that requests a resource through SuspendLazy doesn't suspend to be created. The resource
// is acquired when the class first awaits it, and only once.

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

class Client

@Inject
class ReportJob(private val client: SuspendLazy<Client>) {
  suspend fun run(): Client = client.await()
}

@DependencyGraph(AppScope::class)
interface AppGraph {
  // Not suspend, because creating ReportJob doesn't acquire the client.
  val reportJob: ReportJob

  @Provides
  @SingleIn(AppScope::class)
  fun client(): Resource<Client> = {
    events += "acquire client"
    onRelease { events += "release client" }
    Client()
  }

  @DependencyGraph.Factory
  fun interface Factory {
    fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val events = mutableListOf<String>()
  val scope = Scope(events)
  val job = createGraphFactory<AppGraph.Factory>().create(scope).reportJob
  assertEquals(emptyList<String>(), events)

  runBlocking { check(job.run() === job.run()) }
  assertEquals(listOf("acquire client"), events)

  scope.close()
  assertEquals(listOf("acquire client", "release client"), events)
  return "OK"
}
