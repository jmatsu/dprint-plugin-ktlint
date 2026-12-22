package io.github.jmatsu.dprint.ktlint.engine.ktlint1;

import com.pinterest.ktlint.cli.ruleset.core.api.RuleSetProviderV3;
import com.pinterest.ktlint.rule.engine.api.Code;
import com.pinterest.ktlint.rule.engine.api.EditorConfigDefaults;
import com.pinterest.ktlint.rule.engine.api.EditorConfigOverride;
import com.pinterest.ktlint.rule.engine.api.KtLintParseException;
import com.pinterest.ktlint.rule.engine.api.KtLintRuleEngine;
import com.pinterest.ktlint.rule.engine.api.LintError;
import com.pinterest.ktlint.rule.engine.core.api.RuleId;
import com.pinterest.ktlint.rule.engine.core.api.RuleProvider;
import com.pinterest.ktlint.rule.engine.core.api.RuleSetId;
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.CodeStyleEditorConfigPropertyKt;
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.EditorConfigProperty;
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.EndOfLinePropertyKt;
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.IndentSizeEditorConfigPropertyKt;
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.IndentStyleEditorConfigPropertyKt;
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.InsertFinalNewLineEditorConfigPropertyKt;
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.MaxLineLengthEditorConfigPropertyKt;
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.RuleExecution;
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.RuleExecutionEditorConfigPropertyKt;

import io.github.jmatsu.dprint.ktlint.engine.api.EngineDiagnostic;
import io.github.jmatsu.dprint.ktlint.engine.api.FormatOutcome;
import io.github.jmatsu.dprint.ktlint.engine.api.KtlintEngine;
import io.github.jmatsu.dprint.ktlint.engine.api.KtlintEngineException;
import io.github.jmatsu.dprint.ktlint.engine.api.KtlintEngineFactory;
import io.github.jmatsu.dprint.ktlint.engine.api.KtlintEngineResult;
import io.github.jmatsu.dprint.ktlint.engine.api.LintViolation;

import kotlin.Pair;
import kotlin.Unit;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;

public final class Ktlint1EngineFactory implements KtlintEngineFactory {
    @Override
    public String ruleSetProviderService() {
        return RuleSetProviderV3.class.getName();
    }

    @Override
    public KtlintEngineResult create(Map<String, String> editorConfigOverrides) {
        List<EngineDiagnostic> diagnostics = new ArrayList<>();
        Set<RuleProvider> ruleProviders = loadRuleProviders();
        Map<String, EditorConfigProperty<?>> properties = declaredProperties(ruleProviders);

        List<Pair<EditorConfigProperty<?>, String>> overrides = new ArrayList<>();
        editorConfigOverrides.forEach(
                (name, value) -> {
                    EditorConfigProperty<?> property = properties.containsKey(name) ? properties.get(name) : ruleExecutionProperty(name);
                    if (property == null) {
                        diagnostics.add(new EngineDiagnostic(name, "No loaded rule declares this .editorconfig property"));
                    } else if (!property.getType().parse(value).isValid()) {
                        diagnostics.add(new EngineDiagnostic(name, "Invalid value '" + value + "'"));
                    } else {
                        overrides.add(new Pair<>(property, value));
                    }
                });

        @SuppressWarnings("unchecked")
        EditorConfigOverride override =
                overrides.isEmpty()
                        ? EditorConfigOverride.Companion.getEMPTY_EDITOR_CONFIG_OVERRIDE()
                        : EditorConfigOverride.Companion.from(overrides.toArray(new Pair[0]));
        KtLintRuleEngine engine =
                new KtLintRuleEngine(
                        ruleProviders,
                        EditorConfigDefaults.Companion.getEMPTY_EDITOR_CONFIG_DEFAULTS(),
                        override,
                        false,
                        FileSystems.getDefault());
        return new KtlintEngineResult(new Engine(engine), diagnostics);
    }

    /** Like ktlint itself, keeps rules with the same id (ktlint 1.2.0's standard ruleset has two condition-wrapping). */
    private Set<RuleProvider> loadRuleProviders() {
        Set<RuleProvider> providers = new LinkedHashSet<>();
        for (RuleSetProviderV3 ruleSet : ServiceLoader.load(RuleSetProviderV3.class, getClass().getClassLoader())) {
            providers.addAll(ruleSet.getRuleProviders());
        }
        return providers;
    }

    /** ktlint 1.x has no property registry; this mirrors the one ktlint 2 has. */
    private static Map<String, EditorConfigProperty<?>> declaredProperties(Set<RuleProvider> ruleProviders) {
        Map<String, EditorConfigProperty<?>> properties = new LinkedHashMap<>();
        for (EditorConfigProperty<?> property :
                List.of(
                        CodeStyleEditorConfigPropertyKt.getCODE_STYLE_PROPERTY(),
                        EndOfLinePropertyKt.getEND_OF_LINE_PROPERTY(),
                        IndentStyleEditorConfigPropertyKt.getINDENT_STYLE_PROPERTY(),
                        IndentSizeEditorConfigPropertyKt.getINDENT_SIZE_PROPERTY(),
                        InsertFinalNewLineEditorConfigPropertyKt.getINSERT_FINAL_NEWLINE_PROPERTY(),
                        MaxLineLengthEditorConfigPropertyKt.getMAX_LINE_LENGTH_PROPERTY())) {
            properties.put(property.getName(), property);
        }
        for (RuleProvider provider : ruleProviders) {
            for (EditorConfigProperty<?> property : provider.createNewRuleInstance().getUsesEditorConfigProperties()) {
                properties.putIfAbsent(property.getName(), property);
            }
        }
        return properties;
    }

    /** {@code ktlint_<ruleset>} or {@code ktlint_<ruleset>_<rule>}. */
    private static EditorConfigProperty<?> ruleExecutionProperty(String name) {
        if (!name.startsWith("ktlint_")) return null;
        String id = name.substring("ktlint_".length()).replaceFirst("_", ":");
        if (id.contains(":") && RuleId.Companion.isValid(id)) {
            return RuleExecutionEditorConfigPropertyKt.createRuleExecutionEditorConfigProperty(new RuleId(id), RuleExecution.enabled);
        }
        if (!id.contains(":") && RuleSetId.Companion.isValid(id)) {
            return RuleExecutionEditorConfigPropertyKt.createRuleSetExecutionEditorConfigProperty(new RuleSetId(id), RuleExecution.enabled);
        }
        return null;
    }

    private static LintViolation violation(LintError error) {
        return new LintViolation(error.getLine(), error.getCol(), error.getRuleId().getValue(), error.getDetail());
    }

    private record Engine(KtLintRuleEngine engine) implements KtlintEngine {
        @Override
        public FormatOutcome format(String text, Path path) {
            List<LintViolation> uncorrected = new ArrayList<>();
            try {
                // The callback Spotless uses: exists across 1.x, autocorrects everything, and flags what it couldn't.
                String formatted =
                        engine.format(
                                Code.Companion.fromSnippetWithPath(text, path),
                                (error, corrected) -> {
                                    if (!corrected) uncorrected.add(violation(error));
                                    return Unit.INSTANCE;
                                });
                return new FormatOutcome(formatted, uncorrected);
            } catch (KtLintParseException e) {
                throw new KtlintEngineException(e.getMessage(), e);
            }
        }
    }
}
