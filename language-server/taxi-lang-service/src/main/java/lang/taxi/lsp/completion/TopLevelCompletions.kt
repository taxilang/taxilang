package lang.taxi.lsp.completion

import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.CompletionList
import org.eclipse.lsp4j.InsertTextFormat
import org.eclipse.lsp4j.jsonrpc.messages.Either

object TopLevelCompletions {
    private val type = CompletionItem().apply {
        insertText = """type $1 {
            |   $0
            |}""".trimMargin()
        kind = CompletionItemKind.Class
        insertTextFormat = InsertTextFormat.Snippet
        documentation = Either.forRight(markdown("""Defines a new type in the taxonomy.
            |
            |examples: 
            |
            |```
            |type Person {
            |   firstName : FirstName as String // Adding an inline type-alias
            |   lastName : LastName // Using a type already declared elsewhere
            |}
            |```
        """.trimMargin()))
        label = "type"
    }
    private val model = CompletionItem().apply {
        insertText = """model $1 {
            |   $0
            |}""".trimMargin()
        kind = CompletionItemKind.Class
        insertTextFormat = InsertTextFormat.Snippet
        documentation = Either.forRight(markdown("""Defines a new model in the taxonomy.
            |You should favour models over types when defining something a system produces (ie.,
            |a contract of a system).
            |
            |examples: 
            |
            |```
            |model Person {
            |   firstName : FirstName as String // Adding an inline type-alias
            |   lastName : LastName // Using a type already declared elsewhere
            |}
            |```
        """.trimMargin()))
        label = "model"
    }
    private val enum = CompletionItem().apply {
        insertText = """enum $1 {
            |   $0
            |}""".trimMargin()
        kind = CompletionItemKind.Enum
        insertTextFormat = InsertTextFormat.Snippet
        documentation = Either.forRight(markdown("""Defines a new enumerated type in the taxonomy.
            |
            |Use enums when you have a predefined set of valid values. 
        """.trimMargin()))
        label = "enum"
    }

    private val typeAlias = CompletionItem().apply {
        insertText = """type alias $0 as $1""".trimMargin()
        kind = CompletionItemKind.Enum
        insertTextFormat = InsertTextFormat.Snippet
        documentation = Either.forRight(markdown("""Defines a type alias.
            |
            |Use type aliases where two types are semantically the same, and 
            |can be used interchangeably.
        """.trimMargin()))
        label = "type alias"
    }

    private val service = CompletionItem().apply {
        insertText = """service $1 {
            |   $0
            |}
        """.trimMargin()
        kind = CompletionItemKind.Enum
        insertTextFormat = InsertTextFormat.Snippet
        documentation = Either.forRight(markdown("""Defines a service.
            TODO
        """.trimMargin()))
        label = "service"
    }

    private val concept = CompletionItem().apply {
        insertText = """concept $1 {
            |   $0
            |}""".trimMargin()
        kind = CompletionItemKind.Interface
        insertTextFormat = InsertTextFormat.Snippet
        documentation = Either.forRight(markdown("""Defines a new concept - a set of things that belong together,
            |without saying how they're structured. Models satisfy concepts.
            |
            |examples:
            |
            |```
            |concept Person {
            |   FirstName,
            |   EmailAddress?
            |}
            |```
        """.trimMargin()))
        label = "concept"
    }

    private val intent = CompletionItem().apply {
        insertText = """intent $1($2): $0"""
        kind = CompletionItemKind.Function
        insertTextFormat = InsertTextFormat.Snippet
        documentation = Either.forRight(markdown("""Defines an intent - an action, independent of the operations that perform it.
            |Operations satisfy intents, and queries can `call` them.
            |
            |examples:
            |
            |```
            |write intent Purchase(ProductSku): OrderId
            |```
        """.trimMargin()))
        label = "intent"
    }

    private val relationship = CompletionItem().apply {
        insertText = """relationship $1: $2 -> $0"""
        kind = CompletionItemKind.Property
        insertTextFormat = InsertTextFormat.Snippet
        documentation = Either.forRight(markdown("""Defines a relationship between two concepts.
            |
            |examples:
            |
            |```
            |relationship worksFor: Person -> LegalEntity?
            |```
        """.trimMargin()))
        label = "relationship"
    }

    val topLevelCompletionItems: List<CompletionItem> = listOf(
            type, enum, typeAlias, service, model, concept, intent, relationship
    )
}