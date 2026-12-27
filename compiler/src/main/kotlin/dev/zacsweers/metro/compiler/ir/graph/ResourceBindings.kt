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
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationWithName
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.irAttribute
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.typeOrNull
import org.jetbrains.kotlin.ir.util.isSuspendFunction
import org.jetbrains.kotlin.name.ClassId

/**
 * The resource bindings this graph owns, in the order it acquires them. A dependency always comes
 * before the resources that depend on it. Validation sets this, and creators read it to decide
 * whether they have to call `metroInit()`.
 */
internal var IrClass.resourceBindingKeys: List<IrTypeKey>? by irAttribute(copyByDefault = false)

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
 * Checks the resource bindings that [node] owns and records the order it acquires them in. Returns
 * false after reporting an error.
 *
 * A resource binding must be scoped, because the graph holds one acquired instance for its whole
 * lifetime. The graph acquires its resources before its creator returns, so the creator must
 * suspend.
 */
context(context: IrMetroContext)
internal fun validateResourceBindings(
  node: GraphNode.Local,
  bindingGraph: IrBindingGraph,
  sortedKeys: List<IrTypeKey>,
  reachableKeys: Set<IrTypeKey>,
): Boolean {
  val resources =
    sortedKeys
      .filter { it in reachableKeys }
      .mapNotNull { bindingGraph.findBinding(it) as? IrBinding.Resource }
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

  val graphDeclaration = node.sourceGraph.sourceGraphIfMetroGraph
  val graphName = graphDeclaration.name.asString()
  if (!context.options.enableSuspendProviders) {
    context.reportCompat(
      graphDeclaration,
      context.metroDiagnostics.METRO_ERROR,
      "Graph $graphName has resource bindings, which require suspend provider support. Enable " +
        "it with the `enableSuspendProviders` option.",
    )
    return false
  }

  val creationFunction = node.resourceCreationFunction()
  if (creationFunction?.isSuspend != true) {
    context.reportCompat(
      sequenceOf(creationFunction, graphDeclaration),
      context.metroDiagnostics.METRO_ERROR,
      "Graph $graphName acquires resource bindings during creation, so it must be created " +
        "through a factory function that suspends.",
    )
    return false
  }

  if (isValid) {
    node.metroGraphOrFail.resourceBindingKeys = resources.map { it.typeKey }
  }
  return isValid
}

/** The function that creates this graph. Dynamic graphs implement the factory they replace. */
private fun GraphNode.Local.resourceCreationFunction(): IrSimpleFunction? {
  metroGraph?.generatedDynamicGraphData?.factoryFunction?.let {
    return it
  }

  val factory = originalCreator ?: creator as? GraphNode.Creator.Factory
  return factory?.function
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
