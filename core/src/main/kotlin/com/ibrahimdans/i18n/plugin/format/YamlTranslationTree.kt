package com.ibrahimdans.i18n.plugin.format

import com.ibrahimdans.i18n.plugin.utils.TextSpan
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Compose
import org.snakeyaml.engine.v2.common.FlowStyle
import org.snakeyaml.engine.v2.common.ScalarStyle
import org.snakeyaml.engine.v2.exceptions.YamlEngineException
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.ScalarNode
import org.snakeyaml.engine.v2.nodes.SequenceNode

/**
 * A YAML translation file read with snakeyaml-engine, the same tree `YamlElementTree` gives over
 * the PSI: the first document's root mapping and the mappings under it are the trees, a scalar or
 * a sequence a leaf. A document whose root is no mapping is a tree without children.
 *
 * An alias (`home: *home`) reads as what it points to, and a merge (`<<: *defaults`) as the keys it
 * brings, which the mapping's own override. Their spans are those of the text they are written in.
 *
 * A key with nothing after its colon has no value element in the PSI, so it is no child here
 * either; a key that is not a scalar is skipped.
 */
class YamlTranslationTree private constructor(
    node: ParsedNode,
    children: List<YamlTranslationTree>?,
) : ParsedNodeTree(node, children) {

    companion object {
        // The default refuses files over 3 MB, and a refused file would read as an invalid one.
        private val settings = LoadSettings.builder().setCodePointLimit(Int.MAX_VALUE).build()

        /** The tree of [text]'s first document; null for text that is not YAML. */
        fun parse(text: String): YamlTranslationTree? =
            try {
                val reader = Reader(text)
                when (val root = Compose(settings).composeAllFromString(text).firstOrNull()) {
                    is MappingNode -> reader.read(root, key = null, keySpan = null)
                    else -> YamlTranslationTree(ParsedNode(null, null, null, root?.let(reader::span) ?: TextSpan(0, text.length)), emptyList())
                }
            } catch (e: YamlEngineException) {
                null
            }
    }

    /**
     * Builds the tree of one parsed text. snakeyaml-engine's marks count code points: [offsets]
     * turns them into char offsets, which only differ past a character outside the BMP (an emoji).
     */
    private class Reader(private val text: String) {
        private val offsets: IntArray? =
            if (text.codePointCount(0, text.length) == text.length) null
            else IntArray(text.codePointCount(0, text.length) + 1).also { table ->
                var offset = 0
                for (codePoint in table.indices) {
                    table[codePoint] = offset
                    if (offset < text.length) offset += Character.charCount(text.codePointAt(offset))
                }
            }

        /** The mappings being read, outermost first: an alias to one of them would never end. */
        private val open = mutableSetOf<Node>()

        fun read(node: Node, key: String?, keySpan: TextSpan?): YamlTranslationTree {
            val span = span(node)
            return when (node) {
                is MappingNode -> YamlTranslationTree(
                    ParsedNode(key, null, keySpan, span),
                    within(node) {
                        entriesOf(node)
                            .filterNot { (_, value) -> isAbsent(value) || value in open }
                            .map { (name, value) -> read(value, name.value, span(name)) }
                    },
                )
                is ScalarNode -> leaf(key, node.value, keySpan, span)
                // A sequence: a leaf whose value is its source text.
                else -> leaf(key, text.substring(span.start, span.end), keySpan, span)
            }
        }

        /** The keys of [mapping] in order, merged ones in place of their `<<`: its own win, then the first merge naming a key. */
        private fun entriesOf(mapping: MappingNode): List<Pair<ScalarNode, Node>> {
            val own = mapping.value.mapNotNull { tuple -> (tuple.keyNode as? ScalarNode)?.let { it to tuple.valueNode } }
            val names = own.mapTo(HashSet()) { it.first.value }
            return own.flatMap { entry ->
                val merged = mergedBy(entry.first, entry.second) ?: return@flatMap listOf(entry)
                merged.filterNot { it in open }
                    .flatMap { within(it) { entriesOf(it) } }
                    .filter { names.add(it.first.value) }
            }
        }

        /** The mappings the key [name] merges — one, or a list of them; null when it is a key like another. */
        private fun mergedBy(name: ScalarNode, value: Node): List<MappingNode>? {
            if (!name.isPlain || name.value != "<<") return null
            val sources = if (value is SequenceNode) value.value else listOf(value)
            return sources.map { it as? MappingNode ?: return null }
        }

        /** [read] with [mapping] among the [open] ones. */
        private fun <T> within(mapping: MappingNode, read: () -> T): T {
            open += mapping
            return read().also { open -= mapping }
        }

        private fun leaf(key: String?, value: String, keySpan: TextSpan?, span: TextSpan): YamlTranslationTree =
            YamlTranslationTree(ParsedNode(key, value, keySpan, span), null)

        fun span(node: Node): TextSpan = TextSpan(start(node), end(node))

        /**
         * Where [node] ends in the source. A block collection's end mark is the next token's start,
         * past the blank lines and comments that follow it, and a block scalar's takes in its line
         * breaks: both end on their last character instead, as their PSI element does. A collection
         * closed by an alias, whose node is the one it points to, higher up, ends before the next token.
         */
        private fun end(node: Node): Int = when {
            node is MappingNode && node.flowStyle == FlowStyle.BLOCK && node.value.isNotEmpty() -> {
                val last = node.value.last()
                when {
                    isAbsent(last.valueNode) -> end(last.keyNode)
                    start(last.valueNode) < start(last.keyNode) -> trimmedEnd(node)
                    else -> end(last.valueNode)
                }
            }
            node is SequenceNode && node.flowStyle == FlowStyle.BLOCK && node.value.isNotEmpty() -> {
                val last = node.value.last()
                val isAlias = start(last) <= start(node) || node.value.dropLast(1).any { start(last) <= start(it) }
                if (isAlias) trimmedEnd(node) else end(last)
            }
            node is ScalarNode && (node.scalarStyle == ScalarStyle.LITERAL || node.scalarStyle == ScalarStyle.FOLDED) -> trimmedEnd(node)
            else -> offset(node.endMark.get().index)
        }

        private fun start(node: Node): Int = offset(node.startMark.get().index)

        /** The end mark of [node], before the whitespace it takes in. */
        private fun trimmedEnd(node: Node): Int {
            val start = start(node)
            var end = offset(node.endMark.get().index)
            while (end > start && text[end - 1].isWhitespace()) end--
            return end
        }

        private fun offset(codePoint: Int): Int = offsets?.get(codePoint) ?: codePoint

        /** The empty scalar standing for a value left out (`key:`), which the PSI has no element for. */
        private fun isAbsent(node: Node): Boolean = node is ScalarNode && node.isPlain && node.value.isEmpty()
    }
}
