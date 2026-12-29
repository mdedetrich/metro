// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.compiler.ir.graph

import dev.zacsweers.metro.compiler.MetroIds
import dev.zacsweers.metro.compiler.ir.IrContextualTypeKey
import dev.zacsweers.metro.compiler.ir.IrMetroContext
import dev.zacsweers.metro.compiler.ir.IrTypeKey
import dev.zacsweers.metro.compiler.ir.ProviderFactory
import dev.zacsweers.metro.compiler.ir.renderForDiagnostic
import dev.zacsweers.metro.compiler.ir.reportCompat
import dev.zacsweers.metro.compiler.ir.sourceGraphIfMetroGraph
import org.jetbrains.kotlin.fir.backend.FirMetadataSource
import org.jetbrains.kotlin.fir.types.abbreviatedType
import org.jetbrains.kotlin.fir.types.classId
import org.jetbrains.kotlin.fir.types.coneTypeOrNull
import org.jetbrains.kotlin.ir.declarations.IrDeclarationWithName
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.typeOrNull
import org.jetbrains.kotlin.ir.util.isSuspendFunction
import org.jetbrains.kotlin.name.ClassId

/**
 * Returns the resource binding for this provider, or null if it isn't one.
 *
 * FIR records the return type's alias because IR has already expanded it. The alias must expand to
 * `suspend Scope.() -> T`. The binding provides `T` with the provider's qualifier, and it depends
 * on `Scope` as well as the provider's own parameters.
 */
context(context: IrMetroContext)
internal fun ProviderFactory.resourceBindingOrNull(): IrBinding.Resource? {
  // Graphs can be validated in parallel, and computing the binding can report errors once.
  synchronized(this) {
    resourceBindingCache?.let {
      return it.binding
    }

    val binding = computeResourceBinding()
    resourceBindingCache = ProviderFactory.ResourceBindingCache(binding)
    return binding
  }
}

/**
 * The key this provider binds. That's the value type for a resource provider and the provider's own
 * type key otherwise.
 */
context(context: IrMetroContext)
internal fun ProviderFactory.boundTypeKey(): IrTypeKey = resourceBindingOrNull()?.typeKey ?: typeKey

context(context: IrMetroContext)
private fun ProviderFactory.computeResourceBinding(): IrBinding.Resource? {
  val alias = (this as? ProviderFactory.Metro)?.returnTypeAlias ?: return null
  val aliasId = ClassId.fromString(alias)
  if (aliasId !in context.options.resourceTypes) {
    return null
  }

  val declaration = realDeclaration as? IrDeclarationWithName ?: function
  val shape = typeKey.type.resourceShapeOrNull()
  if (shape == null) {
    context.reportCompat(
      declaration,
      context.metroDiagnostics.METRO_ERROR,
      "Resource type ${aliasId.asFqNameString()} must expand to a `suspend Scope.() -> T` " +
        "function type.",
    )
    return null
  }

  if (annotations.isIntoMultibinding) {
    context.reportCompat(
      declaration,
      context.metroDiagnostics.METRO_ERROR,
      "Resource bindings can't contribute to multibindings.",
    )
    return null
  }

  return IrBinding.Resource(
    provided = providedBinding,
    contextualTypeKey = IrContextualTypeKey(IrTypeKey(shape.second, typeKey.qualifier)),
    scopeKey = IrContextualTypeKey(IrTypeKey(shape.first)),
  )
}

/** Splits `suspend Scope.() -> T` into its scope and value types. */
private fun IrType.resourceShapeOrNull(): Pair<IrType, IrType>? {
  val type = this as? IrSimpleType ?: return null
  if (!type.isSuspendFunction()) {
    return null
  }

  // A suspend function type with one parameter has the parameter type and then the return type.
  val arguments = type.arguments.map { it.typeOrNull ?: return null }
  if (arguments.size != 2) {
    return null
  }

  return arguments[0] to arguments[1]
}

/**
 * Checks the resource bindings that [node] uses. Returns false after reporting an error.
 *
 * A resource binding must be scoped, because the graph acquires it once and keeps it until its
 * scope releases it. Acquiring a resource suspends, so the graph needs suspend provider support.
 */
context(context: IrMetroContext)
internal fun validateResourceBindings(
  node: GraphNode.Local,
  bindingGraph: IrBindingGraph,
  reachableKeys: Set<IrTypeKey>,
): Boolean {
  val resources = reachableKeys.mapNotNull { bindingGraph.findBinding(it) as? IrBinding.Resource }
  if (resources.isEmpty()) {
    return true
  }

  var isValid = true
  for (resource in resources) {
    if (resource.scope == null) {
      context.reportCompat(
        resource.reportableDeclaration,
        context.metroDiagnostics.METRO_ERROR,
        "Resource binding ${resource.typeKey.renderForDiagnostic(short = false)} must be scoped. " +
          "The graph acquires it once and keeps it until its scope releases it.",
      )
      isValid = false
    }
  }

  if (!context.options.enableSuspendProviders) {
    val graphDeclaration = node.sourceGraph.sourceGraphIfMetroGraph
    context.reportCompat(
      graphDeclaration,
      context.metroDiagnostics.METRO_ERROR,
      "Graph ${graphDeclaration.name.asString()} has resource bindings, which require suspend " +
        "provider support. Enable it with the `enableSuspendProviders` option.",
    )
    return false
  }

  return isValid
}

/**
 * Reads the type alias of [function]'s declared return type from its FIR declaration, if it expands
 * to a `suspend Scope.() -> T` shape.
 *
 * FIR keeps the alias on the expanded type. IR has lost it by the time it builds binding graphs.
 * The provider factory generator records the alias in `@CallableMetadata` too, but it doesn't run
 * when Metro generates factory classes in IR. Like that generator, this doesn't filter by
 * `resourceTypes`, because the graph that reads the alias can be in another module.
 */
internal fun firResourceAlias(function: IrSimpleFunction): String? {
  val property = function.correspondingPropertySymbol?.owner
  val declaration =
    (function.metadata as? FirMetadataSource.Function)?.fir
      ?: (property?.metadata as? FirMetadataSource.Property)?.fir
      ?: return null
  val type = declaration.returnTypeRef.coneTypeOrNull ?: return null
  val alias = type.abbreviatedType?.classId ?: return null
  return alias.takeIf { type.classId == MetroIds.ClassIds.SuspendFunction1 }?.asString()
}

/**
 * Returns the resource bindings that [binding] waits for when it's created.
 *
 * These are the resources its dependencies reach through plain requests, through any number of
 * other bindings. For a resource binding, that starts at its provider's dependencies. The search
 * stops at each resource, because that resource acquires its own dependencies the same way. It also
 * stops at deferred requests, such as `SuspendLazy<T>`, because creating the binding doesn't await
 * those.
 */
internal fun resourceAcquisitionWaits(
  binding: IrBinding,
  bindingGraph: IrBindingGraph,
): List<IrContextualTypeKey> {
  val dependencies =
    if (binding is IrBinding.Resource) {
      binding.provided.dependencies
    } else {
      binding.dependencies
    }
  val waits = mutableListOf<IrContextualTypeKey>()
  val visited = mutableSetOf(binding.typeKey)
  val pending = ArrayDeque(dependencies)
  while (pending.isNotEmpty()) {
    val request = pending.removeFirst()
    val isNewPlainRequest = !request.isDeferrable && visited.add(request.typeKey)
    if (!isNewPlainRequest) {
      continue
    }

    when (val binding = bindingGraph.findBinding(request.typeKey)) {
      is IrBinding.Resource -> waits += IrContextualTypeKey(request.typeKey)
      // Neither creates the requested values while the provider acquires.
      is IrBinding.AssistedFactory,
      is IrBinding.GraphDependency,
      null -> {}
      else -> pending += binding.dependencies
    }
  }

  return waits
}
