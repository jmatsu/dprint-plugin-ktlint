package io.github.jmatsu.dprint.ktlint.testruleset

import com.intellij.lang.ASTNode
import io.github.ktlint.core.cli.ruleset.core.api.RuleSetV2Provider
import io.github.ktlint.core.rule.engine.core.api.ElementType
import io.github.ktlint.core.rule.engine.core.api.RuleId
import io.github.ktlint.core.rule.engine.core.api.RuleSetId
import io.github.ktlint.core.rule.engine.core.api.RuleV2
import io.github.ktlint.core.rule.engine.core.api.RuleV2Provider
import io.github.ktlint.core.rule.engine.core.api.editorconfig.EditorConfig
import io.github.ktlint.core.rule.engine.core.api.editorconfig.EditorConfigProperty
import io.github.ktlint.core.rule.engine.core.api.replaceTextWith
import org.ec4j.core.model.PropertyType

class TestRuleSetProvider : RuleSetV2Provider(RuleSetId("dprint-test")) {
    override fun getRuleProviders(): Set<RuleV2Provider> =
        setOf(
            RuleV2Provider { MarkerCommentRule() },
            RuleV2Provider { NoForbiddenIdentifierRule() },
        )
}

val MARKER_PROPERTY: EditorConfigProperty<String> =
    EditorConfigProperty(
        type =
            PropertyType(
                "dprint_test_marker",
                "Comment marker rewritten to TODO",
                PropertyType.PropertyValueParser.IDENTITY_VALUE_PARSER,
            ),
        defaultValue = "XXX",
    )

/** Rewrites `// XXX` comments to `// TODO`; the marker is configurable through `.editorconfig`. */
class MarkerCommentRule : RuleV2(RuleId("dprint-test:marker-comment"), About(), usesEditorConfigProperties = setOf(MARKER_PROPERTY)) {
    private var marker = MARKER_PROPERTY.defaultValue

    override fun beforeFirstNode(editorConfig: EditorConfig) {
        marker = editorConfig[MARKER_PROPERTY]
    }

    override fun beforeVisitChildNodes(node: ASTNode) {
        if (node.elementType != ElementType.EOL_COMMENT || !node.text.contains(marker)) return
        emit(node.startOffset, "Use TODO instead of $marker") { node.replaceTextWith(node.text.replace(marker, "TODO")) }
    }
}

class NoForbiddenIdentifierRule : RuleV2(RuleId("dprint-test:no-forbidden"), About()) {
    override fun beforeVisitChildNodes(node: ASTNode) {
        if (node.elementType == ElementType.IDENTIFIER && node.text == "forbidden") {
            emit(node.startOffset, "Identifier 'forbidden' is not allowed")
        }
    }
}
