package lang.taxi.codegen.ts.react

import lang.taxi.TaxiDocument
import lang.taxi.codegen.BaseCodeGenerator
import lang.taxi.codegen.GeneratedCode
import lang.taxi.codegen.ts.TypescriptModelGenerator
import lang.taxi.query.TaxiQlQuery
import java.nio.file.Path
import java.nio.file.Paths

class ReactCodegen : BaseCodeGenerator() {
   override fun generateCodeForQueries(
      queries: Set<TaxiQlQuery>,
      entry: Path,
      src: TaxiDocument
   ): List<GeneratedCode> {
      val returnTypes = queries.map { it.returnType }
      val (typescriptNames, modelCode) = TypescriptModelGenerator(returnTypes)
         .build()

      return queries.mapIndexed { index, taxiQlQuery ->
         val queryName = queryNameOrDefault(taxiQlQuery, index, entry)
         val outputFilename = "${queryName}.tql.ts"

         val modelCode = TypescriptModelGenerator(taxiQlQuery.returnType)
            .build()
         GeneratedCode(
            Paths.get(outputFilename),
            "TODO"
         )
      }
   }


}


