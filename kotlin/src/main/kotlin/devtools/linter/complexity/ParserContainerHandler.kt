package devtools.linter.complexity
import devtools.linter.ConstantOrderViolation
import devtools.linter.KDocViolation
import devtools.linter.NestedClassOrderViolation
import devtools.linter.kdoc.KDocBuffer

internal class ParserContainerHandler(private val parser: KotlinComplexityParser) {
    /**
     * Parses a `class`, `interface`, or `object` container and checks order and convention rules.
     *
     * @param scope Enclosing container names.
     * @param state Pending declaration state.
     * @param orderState Enclosing container ordering state.
     * @param overrideLine Optional start line when preceded by `fun` (`fun interface`).
     * @param isFunInterface True when preceded by the `fun` modifier (`fun interface`).
     */
    fun handleContainerDeclaration(
        scope: List<String>,
        state: DeclarationState,
        orderState: BlockOrderState,
        overrideLine: Int? = null,
        isFunInterface: Boolean = false
    ) {
        val isCompanionObject = parser.tokens.kind == TokenKind.KW_OBJECT && state.pendingCompanion
        val containerKind = parser.tokens.kind
        val containerLine = overrideLine ?: parser.tokens.line
        val headerIndent = if (state.startIndent >= 0)
            state.startIndent
        else
            parser.tokens.lineIndent
        val wasAfterNonConstant = orderState.seenNonConstantMember
        val wasAfterNonNested = orderState.seenNonNestedMember
        val suppressed = state.suppressed
        val visibility = state.visibility
        val isNestedTest = state.isNestedTestAnnotated
        val hasDisplayName = state.hasDisplayName
        val isSerializable = state.hasSerializableAnnotation
        val isSealedOrExternal = state.isSealedOrExternal
        val effectiveMockKExtension = orderState.hasMockKExtension || state.hasMockKExtension || suppressed
        val hasForbiddenSee = parser.kdocOptions.enabled &&
            parser.kdocOptions.forbidSee &&
            !suppressed &&
            parser.tokens.kdocBuffer?.isAttachedTo(state.startTokenIndex) == true &&
            parser.tokens.kdocBuffer.hasSee

        if (isCompanionObject)
            orderState.seenNonNestedMember = true

        val containerName = readContainerNameBeforeHeader(isCompanionObject)
        recordDeclaredType(scope, containerName, isCompanionObject, isFunInterface)
        if (hasForbiddenSee) {
            parser.collector.addKDoc(
                KDocViolation(
                    parser.displayPath,
                    parser.qualify(scope, containerName),
                    containerLine,
                    KDocBuffer.FORBIDDEN_SEE_TAG
                )
            )
        }
        checkContainerConventionsAndOrder(
            scope = scope,
            containerKind = containerKind,
            containerName = containerName,
            containerLine = containerLine,
            visibility = visibility,
            isCompanionObject = isCompanionObject,
            isNestedTest = isNestedTest,
            hasDisplayName = hasDisplayName,
            wasAfterNonNested = wasAfterNonNested,
            suppressed = suppressed
        )
        val hadConstants = parseContainerBody(
            scope = scope,
            name = containerName,
            containerLine = containerLine,
            headerIndent = headerIndent,
            isInterface = containerKind == TokenKind.KW_INTERFACE,
            isFunInterface = isFunInterface,
            isSealedOrExternal = isSealedOrExternal,
            isSerializable = isSerializable,
            isEnum = state.pendingEnum,
            suppressed = suppressed,
            effectiveMockKExtension = effectiveMockKExtension
        )
        recordCompanionConstantOrder(
            scope = scope,
            isCompanionObject = isCompanionObject,
            hadConstants = hadConstants,
            wasAfterNonConstant = wasAfterNonConstant,
            suppressed = suppressed,
            containerLine = containerLine,
            orderState = orderState
        )
        parser.headerAndAnnotations.resetDeclarationState(state)
    }

    /**
     * Consumes the container keyword and optional identifier to compute its display name.
     *
     * @param isCompanionObject True when parsing a `companion object`.
     * @return Simple container name, `Companion`, or `<anonymous>`.
     */
    private fun readContainerNameBeforeHeader(isCompanionObject: Boolean): String {
        val containerKind = parser.tokens.kind
        parser.tokens.advance()
        val declaredName = if (parser.tokens.kind == TokenKind.IDENTIFIER) {
            val id = parser.tokens.text
            parser.tokens.advance()
            id
        } else {
            null
        }
        return resolveContainerName(containerKind, isCompanionObject, declaredName)
    }

    /**
     * Records a declared type for cross-file `same-module-extension` resolution.
     *
     * @param scope Enclosing container names.
     * @param containerName Simple name of the declared container.
     * @param isCompanionObject True for `companion object` declarations (skipped).
     * @param isFunInterface True when declared as a `fun interface`.
     */
    private fun recordDeclaredType(
        scope: List<String>,
        containerName: String,
        isCompanionObject: Boolean,
        isFunInterface: Boolean
    ) {
        if (!parser.styleOptions.enabled || !parser.styleOptions.sameModuleExtension)
            return
        if (isCompanionObject || containerName == "<anonymous>")
            return
        val target = parser.declaredTypes
            ?: ArrayList<DeclaredType>(4)
                .also { parser.declaredTypes = it }
        target.add(
            DeclaredType(
                simpleName = containerName,
                qualifiedName = parser.qualify(scope, containerName),
                packageName = parser.currentPackageName,
                moduleRoot = parser.moduleRoot,
                isFunInterface = isFunInterface
            )
        )
    }

    /**
     * Runs top-level DTO/visibility checks, nested-class order checks, and `@Nested` `@DisplayName`.
     *
     * @param scope Enclosing container names.
     * @param containerKind Keyword kind (`class`, `interface`, or `object`).
     * @param containerName Simple name of the container.
     * @param containerLine Opening line number of the container.
     * @param visibility Resolved visibility modifier.
     * @param isCompanionObject True for `companion object` declarations.
     * @param isNestedTest True when annotated with `@Nested`.
     * @param hasDisplayName True when annotated with `@DisplayName`.
     * @param wasAfterNonNested True if non-nested members appeared earlier in [scope].
     * @param suppressed True when annotated with `@Suppress`.
     */
    private fun checkContainerConventionsAndOrder(
        scope: List<String>,
        containerKind: TokenKind,
        containerName: String,
        containerLine: Int,
        visibility: String,
        isCompanionObject: Boolean,
        isNestedTest: Boolean,
        hasDisplayName: Boolean,
        wasAfterNonNested: Boolean,
        suppressed: Boolean
    ) {
        if (scope.isEmpty()) {
            checkTopLevelContainerConventions(
                containerKind = containerKind,
                containerName = containerName,
                containerLine = containerLine,
                visibility = visibility,
                suppressed = suppressed
            )
        } else {
            checkNestedContainerOrder(
                scope = scope,
                containerName = containerName,
                containerLine = containerLine,
                isCompanionObject = isCompanionObject,
                isNestedTest = isNestedTest,
                wasAfterNonNested = wasAfterNonNested,
                suppressed = suppressed
            )
        }

        if (isMissingNestedDisplayName(isNestedTest, hasDisplayName, suppressed)) {
            parser.collector.addConvention(
                "test-display-name",
                containerLine,
                "@Nested test class '$containerName' must be annotated with @DisplayName."
            )
        }
    }

    /**
     * Validates top-level container visibility and single-DTO-per-file rules.
     *
     * @param containerKind Keyword kind (`class`, `interface`, or `object`).
     * @param containerName Simple name of the container.
     * @param containerLine Opening line number of the container.
     * @param visibility Resolved visibility modifier.
     * @param suppressed True when annotated with `@Suppress`.
     */
    private fun checkTopLevelContainerConventions(
        containerKind: TokenKind,
        containerName: String,
        containerLine: Int,
        visibility: String,
        suppressed: Boolean
    ) {
        parser.propertyHandler.checkTopLevelInternalConvention(
            emptyList(),
            visibility,
            suppressed,
            containerName,
            containerLine
        )
        if (!parser.conventionOptions.enabled || !parser.conventionOptions.isDtoFile || suppressed)
            return
        if (parser.conventionOptions.oneDtoClassPerFile && containerKind == TokenKind.KW_CLASS) {
            parser.topLevelDtoClassCount++
            if (parser.topLevelDtoClassCount > 1) {
                parser.collector.addConvention(
                    "dto-one-class-per-file",
                    containerLine,
                    "DTO file must declare at most one DTO class (found '$containerName')."
                )
            }
        }
    }

    /**
     * Emits a [NestedClassOrderViolation] when a nested type follows non-nested class members.
     *
     * @param scope Enclosing container names.
     * @param containerName Simple name of the nested type.
     * @param containerLine Opening line number of the nested type.
     * @param isCompanionObject True for `companion object` declarations (exempt).
     * @param isNestedTest True for `@Nested` test classes (exempt).
     * @param wasAfterNonNested True when non-nested members preceded this declaration.
     * @param suppressed True when annotated with `@Suppress`.
     */
    private fun checkNestedContainerOrder(
        scope: List<String>,
        containerName: String,
        containerLine: Int,
        isCompanionObject: Boolean,
        isNestedTest: Boolean,
        wasAfterNonNested: Boolean,
        suppressed: Boolean
    ) {
        if (!parser.checkNestedClassOrder || isCompanionObject || suppressed)
            return
        if (wasAfterNonNested && !isNestedTest) {
            parser.collector.addNestedClassOrder(
                NestedClassOrderViolation(
                    path = parser.displayPath,
                    containerName = scope.joinToString("."),
                    nestedClassName = containerName,
                    line = containerLine
                )
            )
        }
    }

    /**
     * Returns whether a `@Nested` test class lacks a required `@DisplayName` annotation.
     *
     * @param isNestedTest True when `@Nested` is present.
     * @param hasDisplayName True when `@DisplayName` is present.
     * @param suppressed True when annotated with `@Suppress`.
     * @return True when a `test-display-name` violation should be reported.
     */
    private fun isMissingNestedDisplayName(
        isNestedTest: Boolean,
        hasDisplayName: Boolean,
        suppressed: Boolean
    ): Boolean =
        parser.conventionOptions.enabled &&
            parser.conventionOptions.isTestFile &&
            !suppressed &&
            parser.conventionOptions.requireDisplayName &&
            isNestedTest &&
            !hasDisplayName

    /**
     * Records constant-order state and reports late constant-bearing `companion object` blocks.
     *
     * @param scope Enclosing container names.
     * @param isCompanionObject True for `companion object` declarations.
     * @param hadConstants True when constants were declared inside the companion object.
     * @param wasAfterNonConstant True when non-constant members preceded the companion object.
     * @param suppressed True when annotated with `@Suppress`.
     * @param containerLine Opening line number of the companion object.
     * @param orderState Enclosing block ordering state.
     */
    private fun recordCompanionConstantOrder(
        scope: List<String>,
        isCompanionObject: Boolean,
        hadConstants: Boolean,
        wasAfterNonConstant: Boolean,
        suppressed: Boolean,
        containerLine: Int,
        orderState: BlockOrderState
    ) {
        if (!isCompanionObject || !hadConstants)
            return
        orderState.foundConstant = true
        if (!parser.checkConstantOrder || scope.isEmpty() || suppressed)
            return
        if (wasAfterNonConstant) {
            parser.collector.addConstantOrder(
                ConstantOrderViolation(
                    path = parser.displayPath,
                    containerName = scope.joinToString("."),
                    memberName = "companion object",
                    line = containerLine
                )
            )
        }
    }

    /**
     * Skips a container's header and parses its `{ ... }` body if present.
     *
     * @param scope Enclosing container names.
     * @param name Simple name of the container.
     * @param containerLine Opening line number of the container.
     * @param headerIndent Leading space indent of the container declaration header.
     * @param isInterface True for `interface` declarations.
     * @param isFunInterface True for `fun interface` declarations.
     * @param isSealedOrExternal True when modified with `sealed` or `external`.
     * @param isSerializable True when annotated with `@Serializable`.
     * @param isEnum True for `enum class` declarations.
     * @param suppressed True when annotated with `@Suppress`.
     * @param effectiveMockKExtension True if MockK extension applies to this class.
     * @return True if constants were declared inside this container.
     */
    private fun parseContainerBody(
        scope: List<String>,
        name: String,
        containerLine: Int,
        headerIndent: Int,
        isInterface: Boolean,
        isFunInterface: Boolean,
        isSealedOrExternal: Boolean,
        isSerializable: Boolean,
        isEnum: Boolean,
        suppressed: Boolean,
        effectiveMockKExtension: Boolean
    ): Boolean {
        val childScope = scope + name
        val valState = ContainerValState(
            isInterface = isInterface,
            isSerializable = isSerializable,
            isFunInterface = isFunInterface
        )
        parser.containerStack.add(valState)
        try {
            val hasSuperTypes = parser.containerHeader.skipContainerHeader(childScope, suppressed)
            if (parser.tokens.kind != TokenKind.LBRACE)
                return false
            val openLine = parser.tokens.line
            val baseIndent = minOf(headerIndent, parser.tokens.lineIndent)
            parser.tokens.advance()
            val hadConstants = parser.parseDeclarationBlock(
                scope = childScope,
                stopAtRBrace = true,
                isEnumBody = isEnum,
                enclosingMockKExtension = effectiveMockKExtension,
                containerName = name,
                containerLine = containerLine,
                openLine = openLine,
                baseIndent = baseIndent
            )
            if (isInterface) {
                checkFunctionalInterfaceStyle(
                    valState = valState,
                    qualifiedName = parser.qualify(scope, name),
                    containerLine = containerLine,
                    hasSuperTypes = hasSuperTypes,
                    isSealedOrExternal = isSealedOrExternal,
                    suppressed = suppressed
                )
            }
            return hadConstants
        } finally {
            parser.containerStack.removeAt(parser.containerStack.lastIndex)
        }
    }

    /**
     * Records a direct property inside an enclosing interface as initially abstract.
     *
     * @param isVal True when declared with `val`, false for `var`.
     */
    fun recordInterfaceProperty(isVal: Boolean) {
        if (parser.containerStack.isEmpty())
            return
        val container = parser.containerStack[parser.containerStack.lastIndex]
        if (!container.isInterface)
            return
        container.abstractPropertyCount++
        container.pendingPropNeedsGet = true
        container.pendingPropNeedsSet = !isVal
    }

    /**
     * Updates pending abstract-property state when an interface property accessor has a body.
     *
     * @param accessorWord Accessor keyword (`get` or `set`).
     */
    fun recordInterfacePropertyAccessor(accessorWord: String) {
        if (parser.containerStack.isEmpty())
            return
        val container = parser.containerStack[parser.containerStack.lastIndex]
        if (!container.isInterface)
            return
        val hadPending = container.pendingPropNeedsGet || container.pendingPropNeedsSet
        if (accessorWord == "get")
            container.pendingPropNeedsGet = false
        else if (accessorWord == "set")
            container.pendingPropNeedsSet = false
        if (hadPending && !container.pendingPropNeedsGet && !container.pendingPropNeedsSet)
            container.abstractPropertyCount--
    }

    /**
     * Returns whether direct functions inside the current container must be tracked for SAM checks.
     *
     * @return True when the innermost container is an interface and the rule is enabled.
     */
    fun isTrackingInterfaceFunctions(): Boolean {
        if (
            !parser.styleOptions.enabled ||
            !parser.styleOptions.functionalInterface ||
            parser.containerStack.isEmpty()
        )
            return false
        return parser.containerStack[parser.containerStack.lastIndex].isInterface
    }

    /**
     * Records function counts and SAM eligibility flags for a direct member of an interface.
     *
     * @param hasBody True when the function defines `{ ... }` or `= ...`.
     * @param hasTypeParams True when the function declares its own `<...>` type parameters.
     * @param hasDefaultParam True when any parameter declares a default value.
     */
    fun recordInterfaceFunction(
        hasBody: Boolean,
        hasTypeParams: Boolean,
        hasDefaultParam: Boolean
    ) {
        if (parser.containerStack.isEmpty())
            return
        val container = parser.containerStack[parser.containerStack.lastIndex]
        if (!container.isInterface)
            return
        container.totalFunctionCount++
        if (hasBody)
            return
        container.abstractFunctionCount++
        if (hasTypeParams)
            container.hasGenericAbstractFunction = true
        if (hasDefaultParam)
            container.hasDefaultParamAbstractFunction = true
    }

    /**
     * Emits `functional-interface` violations for single-function interfaces and multi-function
     * `fun interface` declarations.
     *
     * @param valState Collected member metrics for the interface body.
     * @param qualifiedName Scope-qualified interface name.
     * @param containerLine One-based declaration line of the interface.
     * @param hasSuperTypes True when the interface header declares supertypes.
     * @param isSealedOrExternal True when modified with `sealed` or `external`.
     * @param suppressed True when annotated with `@Suppress`.
     */
    private fun checkFunctionalInterfaceStyle(
        valState: ContainerValState,
        qualifiedName: String,
        containerLine: Int,
        hasSuperTypes: Boolean,
        isSealedOrExternal: Boolean,
        suppressed: Boolean
    ) {
        if (!parser.styleOptions.enabled || !parser.styleOptions.functionalInterface || suppressed)
            return
        if (valState.isFunInterface) {
            if (valState.totalFunctionCount > 1) {
                parser.collector.addStyle(
                    "functional-interface",
                    containerLine,
                    "Functional interface '$qualifiedName' declares ${valState.totalFunctionCount} " +
                        "functions; declare it as a regular 'interface' instead."
                )
            }
            return
        }
        if (canBeFunctionalInterface(valState, hasSuperTypes, isSealedOrExternal)) {
            parser.collector.addStyle(
                "functional-interface",
                containerLine,
                "Interface '$qualifiedName' has a single abstract function; " +
                    "declare it as a 'fun interface'."
            )
        }
    }

    /**
     * Returns whether a regular interface satisfies all Kotlin constraints for `fun interface`.
     *
     * @param valState Collected member metrics for the interface body.
     * @param hasSuperTypes True when the interface header declares supertypes.
     * @param isSealedOrExternal True when modified with `sealed` or `external`.
     * @return True when the interface can and should be declared as a `fun interface`.
     */
    private fun canBeFunctionalInterface(
        valState: ContainerValState,
        hasSuperTypes: Boolean,
        isSealedOrExternal: Boolean
    ): Boolean {
        if (hasSuperTypes || isSealedOrExternal || valState.abstractPropertyCount > 0)
            return false
        if (valState.totalFunctionCount != 1 || valState.abstractFunctionCount != 1)
            return false
        return !valState.hasGenericAbstractFunction && !valState.hasDefaultParamAbstractFunction
    }

    /**
     * Computes the display name for a parsed class, interface, object, or companion object.
     *
     * @param containerKind Keyword kind (`class`, `interface`, or `object`).
     * @param isCompanion True when preceded by `companion`.
     * @param declaredName Explicit identifier name, or null for unnamed declarations.
     * @return Qualified segment name for diagnostics.
     */
    private fun resolveContainerName(
        containerKind: TokenKind,
        isCompanion: Boolean,
        declaredName: String?
    ): String {
        if (containerKind == TokenKind.KW_OBJECT && isCompanion)
            return declaredName ?: "Companion"
        return declaredName ?: "<anonymous>"
    }
}
