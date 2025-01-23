package lang.taxi.codegen.ts.react

import lang.taxi.TaxiDocument
import lang.taxi.codegen.BaseCodeGenerator
import lang.taxi.codegen.GeneratedCode
import lang.taxi.codegen.ts.TypedQueryGenerator
import lang.taxi.codegen.ts.TypescriptModelGenerator
import lang.taxi.query.TaxiQlQuery
import lang.taxi.types.QualifiedName

class ReactCodegen : BaseCodeGenerator() {
   override fun generateCodeForQueries(
      queries: Set<TaxiQlQuery>,
      src: TaxiDocument
   ): List<GeneratedCode> {
      val returnTypes = queries.map { query -> query.returnType }

      // By default, query response types have a name of AnonymousTypeXxxxx
      // Here we rename them to something more human-friendly
      val renamedReturnTypes = queries.map { query ->
         query.returnType.toQualifiedName() to QualifiedName.from("${query.name.typeName}Result")
      }.toMap()


      val (typescriptNames, modelCode) = TypescriptModelGenerator(returnTypes, nameSubstitutions = renamedReturnTypes)
         .build()

      val queryCode = queries.map {  taxiQlQuery ->
         val returnTypeName = taxiQlQuery.returnType.toQualifiedName()
         val generatedResponseType = typescriptNames[returnTypeName] ?: error("Expected a typescript to be generated for return type from query ${taxiQlQuery.name} (${returnTypeName.parameterizedName}) but one was not found")
         TypedQueryGenerator().generate(taxiQlQuery, generatedResponseType)
      }
      return listOf(modelCode) + queryCode
   }


}


