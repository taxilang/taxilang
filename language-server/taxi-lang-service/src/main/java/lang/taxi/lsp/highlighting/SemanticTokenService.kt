package lang.taxi.lsp.highlighting

import lang.taxi.TaxiDocument
import lang.taxi.TaxiLexer
import lang.taxi.TaxiParser
import lang.taxi.TaxiParser.ConceptDeclarationContext
import lang.taxi.TaxiParser.ConceptMemberContext
import lang.taxi.TaxiParser.IdentifierContext
import lang.taxi.TaxiParser.IntentDeclarationContext
import lang.taxi.TaxiParser.OperationSignatureContext
import lang.taxi.TaxiParser.RelationshipDeclarationContext
import lang.taxi.TaxiParser.TypeKindContext
import lang.taxi.findNamespace
import lang.taxi.types.Concept
import lang.taxi.types.Named
import lang.taxi.types.QualifiedName
import lang.taxi.lsp.CompilationResult
import lang.taxi.lsp.utils.compiledPolicyTarget
import lang.taxi.lsp.utils.enclosingPolicyTarget
import lang.taxi.policies.PolicyTarget
import org.antlr.v4.runtime.ParserRuleContext
import org.antlr.v4.runtime.RuleContext
import org.antlr.v4.runtime.Token
import org.antlr.v4.runtime.tree.TerminalNode
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.SemanticTokens
import java.util.concurrent.CompletableFuture

class SemanticTokenService {
   companion object {
      val operators = setOf(
         TaxiLexer.MULT,
         TaxiLexer.DIV,
         TaxiLexer.PLUS,
         TaxiLexer.MINUS,
         TaxiLexer.MOD,
         TaxiLexer.GT,
         TaxiLexer.GE,
         TaxiLexer.LT,
         TaxiLexer.LE,
         TaxiLexer.EQ,
         TaxiLexer.NQ,
         TaxiLexer.COALESCE,
         TaxiLexer.LOGICAL_OR,
         TaxiLexer.LOGICAL_AND,
      )
      val punctuation = setOf(
         TaxiLexer.LPAREN,
         TaxiLexer.RPAREN,
      )

      val keywords = setOf(
         "namespace",
         "import",
         "parameter",
         "closed",
         "type",
         "model",
         "inherits",
         "by",
         "annotation",
         "enum",
         "lenient",
         "synonym",
         "of",
         "alias",
         "as",
         "service",
         "operation",
         "table",
         "stream",
         "lineage",
         "consumes",
         "stores",
         "read",
         "write",
         "policy",
         "against",
         "internal",
         "external",
         "declare",
         "function",
         "extension",
         "query",
         "find",
         "map",
         "given",
         "when",
         "else",
         "this",
         "using",
         "excluding",
         "call",
         "with",
         "concept",
         "intent",
         "relationship",
         "satisfies",
      )
      val tokensToIndex: Map<TaxiSemanticTokenType, Int> = TaxiSemanticTokenType.values()
         .associateWith { SemanticTokenTypes.ALL.indexOf(it.tokenType) }
   }

   fun computeTokens(
      lastCompilationResult: CompilationResult,
      lastSuccessfulCompilation: CompilationResult?,
      uri: String,
      range: Range?
   ): CompletableFuture<SemanticTokens> {
      val semanticTokens = highlightTokens(lastCompilationResult, lastSuccessfulCompilation, uri)
      val tokensInVsCodeFormat = semanticTokens.flatMap { it.toIntArray() }
      return CompletableFuture.completedFuture(SemanticTokens(tokensInVsCodeFormat))
   }

   fun highlightTokens(
      lastCompilationResult: CompilationResult,
      lastSuccessfulCompilation: CompilationResult?,
      uri: String
   ): List<SemanticHighlightToken> {
      val tokenTable = lastCompilationResult.compiler.tokens.tokenStore.tokenTable(uri)
      val rootToken = tokenTable.values().first()
      // Used to work out what a name refers to (eg: whether a policy targets a type or a service).
      // The current compilation comes first, as it matches what is in the editor.
      val documents = listOfNotNull(lastCompilationResult.document, lastSuccessfulCompilation?.document)
      return semanticTokensFromContext(rootToken, documents = documents)
   }

   fun semanticTokensFromContext(
      ctx: ParserRuleContext,  // The parsed context from your compiler
      tokenTypes: List<String> = SemanticTokenTypes.ALL,
      tokenModifiers: List<String> = SemanticTokenModifiers.ALL,
      documents: List<TaxiDocument> = emptyList()
   ): List<SemanticHighlightToken> {
      val semanticTokens = mutableListOf<SemanticHighlightToken>()
      var prevLine = 0
      var prevChar = 0

      // Walk through the context's tokens
      for (i in 0 until ctx.childCount) {
         val child = ctx.getChild(i)
         when (child) {
            is TerminalNode -> {
               val token = child.symbol
               val line = token.line - 1  // Convert to 0-based
               val startChar = token.charPositionInLine
               val deltaLine = line - prevLine
               val deltaChar = if (deltaLine == 0) startChar - prevChar else startChar

               // Map the token type based on your grammar
               val taxiTokenType: TaxiSemanticTokenType = when {
                  token.type == -1 -> continue // EOF
                  operators.contains(token.type) -> TaxiSemanticTokenType.OPERATOR
                  punctuation.contains(token.type) -> TaxiSemanticTokenType.PUNCTUATION
                  // Example mappings - adjust based on your Taxi grammar
                  token.type == TaxiLexer.IdentifierToken -> {
                     getIdentifierKind(child, token, documents)
                  }

                  TaxiLexer.ruleNames.getOrNull(token.type)?.startsWith("T__") ?: false -> {
                     // These are T__ rules -- which are basically tokens that we haven't defined names
                     // for. Things like . fall into this category.
                     // Just ignore them.
                     continue
                  }


                  token.type == TaxiLexer.IntegerLiteral -> TaxiSemanticTokenType.NUMERIC_LITERAL
                  token.type == TaxiLexer.BooleanLiteral -> TaxiSemanticTokenType.NUMERIC_LITERAL
                  token.type == TaxiLexer.DecimalLiteral -> TaxiSemanticTokenType.NUMERIC_LITERAL
                  token.type == TaxiLexer.StringLiteral -> TaxiSemanticTokenType.STRING_LITERAL
                  // Soft keywords (like `table` or `intent`) can also be used as names.  Only colour them as keywords when they aren't.
                  child.parent is IdentifierContext -> getIdentifierKind(child, token, documents)
                  keywords.contains(token.text) -> TaxiSemanticTokenType.KEYWORD

                  else -> {
                     // TODO: Add more mappings here...
                     continue
                  }
               }

               // Determine modifiers based on context
               val modifiers = buildModifiers(child.parent as RuleContext?, tokenModifiers)

               // LSP format: line delta, character delta, length, token type, modifiers
               semanticTokens.add(
                  SemanticHighlightToken(
                     deltaLine,
                     deltaChar,
                     token.text.length,
                     taxiTokenType,
                     modifiers
                  )
               )

               prevLine = line
               prevChar = startChar
            }

            is ParserRuleContext -> {
               // Recursively process nested contexts
               semanticTokens.addAll(semanticTokensFromContext(child, tokenTypes, tokenModifiers, documents))
            }
         }
      }
      return semanticTokens
   }

   private fun getIdentifierKind(child: TerminalNode, token: Token, documents: List<TaxiDocument>): TaxiSemanticTokenType {
      val policyTarget = enclosingPolicyTarget(child.parent as? ParserRuleContext)
      if (policyTarget != null) {
         policyTargetTokenType(child, policyTarget, documents)?.let { return it }
      }
      // The rule that this name belongs to - eg: the declaration it names.
      // A name in a concept narrowing a relationship (fbc.hasIssuer -> BondIssuer) is part of a qualified name.
      val owner = (child.parent as? IdentifierContext)?.parent?.let { parent ->
         if (parent is TaxiParser.QualifiedNameContext && parent.parent is ConceptMemberContext) parent.parent else parent
      }
      return when {
         child.parent is TypeKindContext && token.text == "model" -> TaxiSemanticTokenType.MODEL
         child.parent is TypeKindContext && token.text == "type" -> TaxiSemanticTokenType.TYPE
         owner is ConceptDeclarationContext -> TaxiSemanticTokenType.CONCEPT
         owner is OperationSignatureContext && owner.parent is IntentDeclarationContext -> TaxiSemanticTokenType.INTENT
         // A relationship's declaration, or a concept narrowing a relationship's target (hasIssuer -> BondIssuer)
         owner is RelationshipDeclarationContext || owner is ConceptMemberContext -> TaxiSemanticTokenType.RELATIONSHIP
         // A relationship a concept lists on its own (isIssuedBy), which reads like a member type
         owner is TaxiParser.QualifiedNameContext && isRelationshipListedInConcept(owner, documents) -> TaxiSemanticTokenType.RELATIONSHIP
         else -> {
            // Unhandled - add a mapping for this
            // THis is a default.
            TaxiSemanticTokenType.ENTITY_NAME
         }
      }
   }

   /**
    * True if [name] is a relationship listed on its own in a concept body - eg: `isIssuedBy` in
    * `concept Bond { Isin, isIssuedBy }`.  It parses like a member type, so the compiled concept says which it is.
    */
   private fun isRelationshipListedInConcept(name: TaxiParser.QualifiedNameContext, documents: List<TaxiDocument>): Boolean {
      val member = name.parent?.parent?.parent as? ConceptMemberContext ?: return false
      if (member.nullableTypeReference()?.typeReference()?.qualifiedName() !== name) return false
      val declaration = member.parent?.parent as? ConceptDeclarationContext ?: return false
      val conceptName = QualifiedName(declaration.findNamespace(), declaration.identifier().text).fullyQualifiedName
      val concept = documents.firstNotNullOfOrNull { document ->
         if (document.containsType(conceptName)) document.type(conceptName) as? Concept else null
      } ?: return false
      return concept.participations.any { participation ->
         val relationshipName = participation.relationship.toQualifiedName()
         name.text == relationshipName.fullyQualifiedName || name.text == relationshipName.typeName
      }
   }

   /**
    * The token type for a name in a policy's target, according to what it refers to:
    *  - `against Trade`                     -> Trade is a type
    *  - `against PaymentService`            -> PaymentService is a service
    *  - `against MoveMoney`                 -> MoveMoney is an intent
    *  - `against PaymentService::transfer`  -> PaymentService is a service, transfer is an operation
    *
    * Names elsewhere in the target (eg: type arguments) return null, and get the default token type.
    */
   private fun policyTargetTokenType(
      child: TerminalNode,
      policyTarget: TaxiParser.PolicyTargetContext,
      documents: List<TaxiDocument>
   ): TaxiSemanticTokenType? {
      val identifier = child.parent as? TaxiParser.IdentifierContext ?: return null
      return when (identifier.parent) {
         // The member, in Service::member
         policyTarget -> TaxiSemanticTokenType.OPERATION
         // The service, in Service::member
         policyTarget.qualifiedName() -> TaxiSemanticTokenType.SERVICE
         // A bare name, which is a type, an intent or a service
         policyTarget.typeReference()?.qualifiedName() -> {
            val declaration = policyTarget.parent as? TaxiParser.PolicyDeclarationContext
            val compiledTarget = declaration?.let { compiledPolicyTarget(it, documents) }
            when {
               compiledTarget is PolicyTarget.ServiceTarget -> TaxiSemanticTokenType.SERVICE
               compiledTarget is PolicyTarget.TypeTarget -> TaxiSemanticTokenType.TYPE
               compiledTarget is PolicyTarget.IntentTarget -> TaxiSemanticTokenType.INTENT
               // The policy didn't compile, so look the name up in the same order as the compiler:
               // a type, then an intent, then a service
               else -> {
                  val name = policyTarget.typeReference().qualifiedName().text
                  when {
                     documents.any { document -> hasName(document.types, name) } -> TaxiSemanticTokenType.TYPE
                     documents.any { document -> hasName(document.intents, name) } -> TaxiSemanticTokenType.INTENT
                     documents.any { document -> hasName(document.services, name) } -> TaxiSemanticTokenType.SERVICE
                     else -> TaxiSemanticTokenType.TYPE
                  }
               }
            }
         }

         else -> null
      }
   }

   /** True if one of [tokens] is called [name], either by its full name or its short name. */
   private fun hasName(tokens: Collection<Named>, name: String): Boolean =
      tokens.any { it.qualifiedName == name || it.toQualifiedName().typeName == name }

   private fun buildModifiers(
      context: RuleContext?,
      tokenModifiers: List<String>
   ): Int {
      var modifierBits = 0

      return 0
      // Example modifier logic - adjust based on your needs
//      when (context) {
//         is YourTypeDeclarationContext -> {
//            modifierBits = modifierBits or (1 shl tokenModifiers.indexOf(SemanticTokenModifiers.DECLARATION))
//         }
//         is YourClosedModelContext -> {
//            modifierBits = modifierBits or (1 shl tokenModifiers.indexOf(SemanticTokenModifiers.READONLY))
//         }
//         // Add more context checks...
//      }
//
//      return modifierBits
   }
}

data class SemanticHighlightToken(
   val line: Int,
   val char: Int,
   val length: Int,
   val tokenType: TaxiSemanticTokenType,
   val modifiers: Int
) {
   private val tokenTypeIndex = tokensToIndex[tokenType]!!

   companion object {
      val tokensToIndex: Map<TaxiSemanticTokenType, Int> = TaxiSemanticTokenType.values()
         .associateWith { SemanticTokenTypes.ALL.indexOf(it.tokenType) }

   }

   // LSP format: line delta, character delta, length, token type, modifiers
   fun toIntArray(): List<Int> {
      return listOf(
         line, char, length, tokenTypeIndex, modifiers
      )
   }
}
