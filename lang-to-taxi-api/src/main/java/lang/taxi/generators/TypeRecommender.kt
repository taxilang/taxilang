package lang.taxi.generators

import lang.taxi.types.PrimitiveType
import lang.taxi.types.QualifiedName

/**
 * Recommends the taxi type for a member of a schema being converted, when the source doesn't
 * declare one. Generators ask this whenever they would otherwise fall back to their default
 * naming for a member; the answer says what to use (if anything) and what else was
 * considered, so that a UI can show why a field got its type and offer the alternatives.
 *
 * Implementations that know the target schema (existing types to match against, documentation,
 * sample data) live outside taxi-lang. [NoOpTypeRecommender] is the default: it recommends
 * nothing, so generators behave exactly as they always have.
 *
 * Policy - which candidate, if any, is worth applying without asking - belongs to the
 * recommender, not the generator.
 */
interface TypeRecommender {
   fun recommend(context: TypeRecommendationContext): TypeRecommendation
}

/**
 * What a generator provides when it asks for a type recommendation: everything it knows
 * about the member it's about to type.
 */
data class TypeRecommendationContext(
   /** The member being typed */
   val member: MemberRef,
   /**
    * The member's name in the source: the property or parameter name, or the operation name
    * for a return type.
    */
   val name: String,
   /** The taxi primitive the source's type maps to */
   val baseType: PrimitiveType,
   /**
    * The source format's own description of the type, eg OpenAPI `string/date-time`, proto
    * `int64`. Null when the format has no type of its own beyond [baseType] - a sampled JSON
    * document, say.
    */
   val formatType: String?,
   /** Documentation the source carries for the member. Null when it carries none. */
   val documentation: String?,
   val enumValues: List<String> = emptyList(),
   /** A few values, when the importer sampled data (Mongo, JDBC). Empty for file-based formats. */
   val sampleValues: List<Any> = emptyList(),
   /**
    * The name the generator would give a new type for this member, following
    * [TypeDefinitionHelper]'s naming (eg `com.acme.debtor.DebtorCode` for `Debtor.debtor_code`).
    * A recommender offering to declare a new type uses this, so the name is the same wherever
    * it's decided.
    */
   val defaultName: QualifiedName,
   val defaultNamespace: String
)

/**
 * A recommender's answer - and, once the generator has acted on it, the record of how a
 * member was typed ([GeneratedTaxiCode.typeRecommendations]).
 */
data class TypeRecommendation(
   /**
    * The candidate to use. From a recommender, null when nothing was worth applying without
    * asking: the generator then types the member by its default, and [candidates] are
    * suggestions only. In [GeneratedTaxiCode.typeRecommendations] it's always set - it's what
    * the generator used (see [resolve]).
    */
   val selected: TypeCandidate?,
   /** Everything considered, best first. Includes [selected] when there is one. */
   val candidates: List<TypeCandidate>
) {
   init {
      require(selected == null || candidates.contains(selected)) { "The selected candidate must be one of the candidates" }
   }

   /**
    * The recommendation as the generator acted on it: this one when it selected a candidate,
    * otherwise with the generator's own default ([defaulted]) selected, ahead of the
    * candidates it didn't take.
    */
   fun resolve(defaulted: () -> TypeCandidate): TypeRecommendation {
      if (selected != null) return this
      val default = defaulted()
      return TypeRecommendation(default, listOf(default) + candidates)
   }

   companion object {
      fun none() = TypeRecommendation(selected = null, candidates = emptyList())
      fun single(candidate: TypeCandidate) = TypeRecommendation(candidate, listOf(candidate))

      /** How a member the source declared a type for was typed: as declared, nothing else considered */
      fun declared(type: QualifiedName, create: Boolean, baseType: PrimitiveType) =
         single(TypeCandidate.declaredInSource(type, create, baseType))
   }
}

data class TypeCandidate(
   val type: QualifiedName,
   /**
    * True to declare [type] in the generated taxi; false to use a type that already exists.
    * The same choice as `create` in the formats' taxi metadata ([SchemaTypeDeclaration]).
    */
   val declareNewType: Boolean,
   /** What a new type inherits from (typically a primitive); null when not declaring one */
   val inheritsFrom: QualifiedName?,
   /**
    * How well the candidate matches, 0 to 100, on the recommender's own scale: a ranking
    * score, not a probability - 90 doesn't mean 90% likely to be right. 100 is reserved for
    * a type the source declares; 0 for the generator's default, which has no evidence to
    * weigh.
    */
   val matchScore: Int,
   /** Why this candidate, in a sentence a user can read */
   val rationale: String,
   /** Which recommender (or source) produced it */
   val recommendedBy: String
) {
   init {
      require(matchScore in 0..100) { "matchScore must be between 0 and 100, but was $matchScore" }
      require(declareNewType == (inheritsFrom != null)) { "A new type needs something to inherit from, and only a new type has one: $type" }
   }

   companion object {
      const val DECLARED_IN_SOURCE = "declared in the source"
      const val GENERATOR_DEFAULT = "default naming"

      /**
       * A type the source declared for the member (`x-taxi-type`, `taxi.dataType`...), reported
       * so that declared members have a provenance like recommended ones. [baseType] is the
       * primitive a declared-new type inherits from.
       */
      fun declaredInSource(type: QualifiedName, create: Boolean, baseType: PrimitiveType): TypeCandidate = TypeCandidate(
         type = type,
         declareNewType = create,
         inheritsFrom = if (create) baseType.toQualifiedName() else null,
         matchScore = 100,
         rationale = "Declared in the source",
         recommendedBy = DECLARED_IN_SOURCE
      )

      /**
       * What the generator did with a member nothing recommended a type for: [type] itself
       * (a primitive, say), or - with [declareNewType] - a new type inheriting [baseType].
       */
      fun generatorDefault(type: QualifiedName, declareNewType: Boolean, baseType: PrimitiveType): TypeCandidate = TypeCandidate(
         type = type,
         declareNewType = declareNewType,
         inheritsFrom = if (declareNewType) baseType.toQualifiedName() else null,
         matchScore = 0,
         rationale = "The generator's default, as nothing in the source says otherwise",
         recommendedBy = GENERATOR_DEFAULT
      )
   }
}

/**
 * Recommends nothing, so generators type members by their default.
 */
object NoOpTypeRecommender : TypeRecommender {
   override fun recommend(context: TypeRecommendationContext): TypeRecommendation = TypeRecommendation.none()
}
