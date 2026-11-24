package lang.taxi.lsp.utils

import org.antlr.v4.runtime.ParserRuleContext
import org.antlr.v4.runtime.Token
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.util.Positions

fun ParserRuleContext.asLineRange(): Range {
    val start = this.start.asPosition()
    val stop  = Position(this.start.line, 0)
    return Range(start,stop)
}
fun ParserRuleContext.asRange(): Range {
    val start = this.start.asPosition()
    val stop  = this.stop.asPositionInclusive()
    return Range(start,stop)
}


fun Position.isBefore(position: Position): Boolean {
   return when {
      this.line < position.line -> true
      this.line == position.line -> this.character < position.character
      else -> false
   }
}
fun Range.contains(position: Position): Boolean {
   return when {
      position.line < this.start.line -> false
      position.line > this.end.line -> false
      position.line == this.start.line && position.line == this.end.line -> position.isBefore(this.end)
      position.line == this.end.line -> position.character <= this.end.character
      else -> true
   }
}

fun Range.isBefore(position: Position): Boolean {
   return when {
      this.start.line < position.line -> true
      this.start.line == position.line -> this.start.character < position.character
      else -> false
   }
}


fun Token.asPosition(): Position {
   return Position(this.line - 1, this.charPositionInLine)
}

private fun Token.asPositionInclusive(): Position {
   return Position(this.line - 1, this.charPositionInLine + this.text.length)
}

/**
 * The compiler's `contextAt()` can return a node that starts after the caret - the last part of the
 * rule that the caret is in.  eg: `BondIssuer`, when the caret is on `hasIssuer` in `hasIssuer -> BondIssuer`,
 * or an operation's return type when the caret is on the operation's name.
 *
 * When that happens, this returns the innermost node of the same rule that does hold the caret.
 * Otherwise (or if no such node is found), the node is returned unchanged.
 */
fun ParserRuleContext.narrowedTo(position: Position): ParserRuleContext {
   if (this.holds(position)) return this
   val rule = this.parent as? ParserRuleContext ?: return this
   return rule.innermostHolding(position) ?: this
}

private fun ParserRuleContext.innermostHolding(position: Position): ParserRuleContext? {
   if (!this.holds(position)) return null
   val child = children.orEmpty()
      .filterIsInstance<ParserRuleContext>()
      .firstNotNullOfOrNull { it.innermostHolding(position) }
   return child ?: this
}

/** True if [position] is between the start of this node and the end of its last token (inclusive). */
private fun ParserRuleContext.holds(position: Position): Boolean {
   val stop = this.stop ?: return false
   val start = this.start.asPosition()
   val end = stop.asPositionInclusive()
   val afterStart = start.line < position.line || (start.line == position.line && start.character <= position.character)
   val beforeEnd = position.line < end.line || (position.line == end.line && position.character <= end.character)
   return afterStart && beforeEnd
}
