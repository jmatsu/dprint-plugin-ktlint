package io.github.jmatsu.dprint.ktlint.testruleset1

import com.pinterest.ktlint.cli.ruleset.core.api.RuleSetProviderV3
import com.pinterest.ktlint.rule.engine.core.api.AutocorrectDecision
import com.pinterest.ktlint.rule.engine.core.api.ElementType
import com.pinterest.ktlint.rule.engine.core.api.Rule
import com.pinterest.ktlint.rule.engine.core.api.RuleAutocorrectApproveHandler
import com.pinterest.ktlint.rule.engine.core.api.RuleId
import com.pinterest.ktlint.rule.engine.core.api.RuleProvider
import com.pinterest.ktlint.rule.engine.core.api.RuleSetId
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.EditorConfig
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.EditorConfigProperty
import org.ec4j.core.model.PropertyType
import org.jetbrains.kotlin.com.intellij.lang.ASTNode
import org.jetbrains.kotlin.com.intellij.psi.impl.source.tree.LeafPsiElement

class TestRuleSetProvider : RuleSetProviderV3(RuleSetId("dprint-test")) {
    override fun getRuleProviders(): Set<RuleProvider> =
        setOf(
            RuleProvider { MarkerCommentRule() },
            RuleProvider { NoForbiddenIdentifierRule() },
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
class MarkerCommentRule :
    Rule(RuleId("dprint-test:marker-comment"), About(), usesEditorConfigProperties = setOf(MARKER_PROPERTY)),
    RuleAutocorrectApproveHandler {
    private var marker = MARKER_PROPERTY.defaultValue

    override fun beforeFirstNode(editorConfig: EditorConfig) {
        marker = editorConfig[MARKER_PROPERTY]
    }

    override fun beforeVisitChildNodes(
        node: ASTNode,
        emit: (offset: Int, errorMessage: String, canBeAutoCorrected: Boolean) -> AutocorrectDecision,
    ) {
        if (node.elementType != ElementType.EOL_COMMENT || !node.text.contains(marker)) return
        if (emit(node.startOffset, "Use TODO instead of $marker", true) == AutocorrectDecision.ALLOW_AUTOCORRECT) {
            (node as LeafPsiElement).rawReplaceWithText(node.text.replace(marker, "TODO"))
        }
    }
}

class NoForbiddenIdentifierRule :
    Rule(RuleId("dprint-test:no-forbidden"), About()),
    RuleAutocorrectApproveHandler {
    override fun beforeVisitChildNodes(
        node: ASTNode,
        emit: (offset: Int, errorMessage: String, canBeAutoCorrected: Boolean) -> AutocorrectDecision,
    ) {
        if (node.elementType == ElementType.IDENTIFIER && node.text == "forbidden") {
            emit(node.startOffset, "Identifier 'forbidden' is not allowed", false)
        }
    }
}
