package org.taxilang.intellij.highlighting

import com.intellij.lexer.Lexer
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.fileTypes.SyntaxHighlighterBase
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.TokenSet
import lang.taxi.TaxiLexer
import org.taxilang.intellij.highlighting.TaxiTokenTypes

import org.taxilang.intellij.highlighting.TaxiTokenTypes.BOOLEAN_LITERAL
import org.taxilang.intellij.highlighting.TaxiTokenTypes.COMMENT
import org.taxilang.intellij.highlighting.TaxiTokenTypes.DECIMAL_LITERAL
import org.taxilang.intellij.highlighting.TaxiTokenTypes.DOCUMENTATION
import org.taxilang.intellij.highlighting.TaxiTokenTypes.FALSE
import org.taxilang.intellij.highlighting.TaxiTokenTypes.IDENTIFIER_TOKEN
import org.taxilang.intellij.highlighting.TaxiTokenTypes.INTEGER_LITERAL
import org.taxilang.intellij.highlighting.TaxiTokenTypes.LINE_COMMENT
import org.taxilang.intellij.highlighting.TaxiTokenTypes.LPAREN
import org.taxilang.intellij.highlighting.TaxiTokenTypes.NAME
import org.taxilang.intellij.highlighting.TaxiTokenTypes.RPAREN
import org.taxilang.intellij.highlighting.TaxiTokenTypes.STRING
import org.taxilang.intellij.highlighting.TaxiTokenTypes.STRING_LITERAL
import org.taxilang.intellij.highlighting.TaxiTokenTypes.TRUE



class TaxiSyntaxHighlighter : SyntaxHighlighterBase() {
   companion object {
      private fun TokenSet.asTextAttributes(attributes: TextAttributesKey): TokensWithConfig {
         val taxiName = "TAXI_${attributes.externalName}"
         val taxiAttributes = TextAttributesKey.createTextAttributesKey(
            taxiName,
            attributes
         )
         return TokensWithConfig(this, arrayOf(taxiAttributes))
      }

      private data class TokensWithConfig(
         val tokens: TokenSet,
         val attributes: Array<TextAttributesKey>
      )

      private val KEYWORDS = TaxiTokenTypes.KEYWORDS.asTextAttributes(DefaultLanguageHighlighterColors.KEYWORD)

      private val LINE_COMMENTS = TokenSet.create(
         LINE_COMMENT
      ).asTextAttributes(DefaultLanguageHighlighterColors.LINE_COMMENT)

      private val BLOCK_COMMENTS = TokenSet.create(
         COMMENT
      ).asTextAttributes(DefaultLanguageHighlighterColors.BLOCK_COMMENT)

      private val DOC_COMMENTS = TokenSet.create(
         DOCUMENTATION
      ).asTextAttributes(DefaultLanguageHighlighterColors.DOC_COMMENT)

      private val STRINGS = TokenSet.create(
         STRING_LITERAL, STRING
      ).asTextAttributes(DefaultLanguageHighlighterColors.STRING)

      private val NUMBERS = TokenSet.create(
         INTEGER_LITERAL, DECIMAL_LITERAL, TaxiTokenTypes.NUMBER
      ).asTextAttributes(DefaultLanguageHighlighterColors.NUMBER)

      private val BOOLEANS = TokenSet.create(
         BOOLEAN_LITERAL, TRUE, FALSE
      ).asTextAttributes(DefaultLanguageHighlighterColors.KEYWORD)

      private val OPERATORS = TokenSet.create(
         TaxiTokenTypes.IN, TaxiTokenTypes.NOT_IN, TaxiTokenTypes.LIKE,
         TaxiTokenTypes.AND, TaxiTokenTypes.OR, TaxiTokenTypes.NOT,
         TaxiTokenTypes.LOGICAL_AND, TaxiTokenTypes.LOGICAL_OR, TaxiTokenTypes.COALESCE,
         TaxiTokenTypes.PLUS, TaxiTokenTypes.MINUS, TaxiTokenTypes.MULT,
         TaxiTokenTypes.DIV, TaxiTokenTypes.MOD,
         TaxiTokenTypes.GT, TaxiTokenTypes.GE, TaxiTokenTypes.LT,
         TaxiTokenTypes.LE, TaxiTokenTypes.EQ, TaxiTokenTypes.NQ,
         TaxiTokenTypes.SPREAD_OPERATOR
      ).asTextAttributes(DefaultLanguageHighlighterColors.OPERATION_SIGN)

      private val PARENTHESES = TokenSet.create(
         LPAREN, RPAREN
      ).asTextAttributes(DefaultLanguageHighlighterColors.PARENTHESES)

      private val IDENTIFIERS = TokenSet.create(
         IDENTIFIER_TOKEN, NAME
      ).asTextAttributes(DefaultLanguageHighlighterColors.IDENTIFIER)

      private val attributeSets: Set<TokensWithConfig> = setOf(
         KEYWORDS,
         LINE_COMMENTS,
         BLOCK_COMMENTS,
         DOC_COMMENTS,
         STRINGS,
         NUMBERS,
         BOOLEANS,
         OPERATORS,
         PARENTHESES,
         IDENTIFIERS
      )
   }

   override fun getHighlightingLexer(): Lexer = TaxiLexerAdapter()

   override fun getTokenHighlights(elementType: IElementType): Array<TextAttributesKey> {
      return attributeSets.firstOrNull { it.tokens.contains(elementType) }
         ?.attributes ?: emptyArray()
   }
}
