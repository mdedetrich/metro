// MODULE: lib
// FILE: Resource.kt
package res

interface ResourceScope

typealias Resource<A> = suspend ResourceScope.() -> A

fun <A> resource(block: suspend ResourceScope.() -> A): Resource<A> = block

// FILE: LibBindings.kt
package lib

import res.Resource
import res.resource

class Pool

@BindingContainer
object LibBindings {
  @Provides fun explicitLib(): Resource<Pool> = resource { Pool() }
}

// MODULE: main(lib)
package app

import lib.LibBindings
import lib.Pool
import res.Resource
import res.ResourceScope
import res.resource

class Db
class Plain
class Other

typealias OtherAlias = Other

@DependencyGraph(bindingContainers = [LibBindings::class])
interface AppGraph {
  val explicit: Resource<Db>
  val expanded: suspend ResourceScope.() -> Plain
  val libPool: Resource<Pool>
  val other: OtherAlias

  @Provides fun explicitProvider(): Resource<Db> = resource { Db() }

  @Provides fun expandedProvider(): suspend ResourceScope.() -> Plain = { Plain() }

  @Provides fun otherProvider(): OtherAlias = Other()
}
