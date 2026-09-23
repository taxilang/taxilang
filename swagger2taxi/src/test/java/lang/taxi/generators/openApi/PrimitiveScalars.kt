package lang.taxi.generators.openApi

import lang.taxi.generators.UntypedScalarTyping

/**
 * The generator typing untyped scalars as it did before 1.73 - the primitive, no semantic
 * type ([UntypedScalarTyping.Primitive]) - for the tests written against that output whose
 * subject is something else: arrays, allOf, services, `x-taxi-type` on models. They double
 * as the regression suite for that option. The default, [UntypedScalarTyping.SemanticType],
 * is covered by [OpenApiUntypedScalarTest] and the fixtures in [OpenApiCompatibilityTest].
 */
val primitiveScalars = GeneratorOptions(untypedScalars = UntypedScalarTyping.Primitive)
