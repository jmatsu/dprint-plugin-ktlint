package io.github.jmatsu.dprint.ktlint.engine.ktlint2;

import io.github.jmatsu.dprint.ktlint.engine.api.EngineDiagnostic;
import io.github.jmatsu.dprint.ktlint.engine.api.FormatOutcome;
import io.github.jmatsu.dprint.ktlint.engine.api.KtlintEngine;
import io.github.jmatsu.dprint.ktlint.engine.api.KtlintEngineException;
import io.github.jmatsu.dprint.ktlint.engine.api.KtlintEngineFactory;
import io.github.jmatsu.dprint.ktlint.engine.api.KtlintEngineResult;
import io.github.jmatsu.dprint.ktlint.engine.api.LintViolation;
import io.github.ktlint.core.cli.ruleset.core.api.RuleSetV2Provider;
import io.github.ktlint.core.rule.engine.api.Code;
import io.github.ktlint.core.rule.engine.api.EditorConfigDefaults;
import io.github.ktlint.core.rule.engine.api.EditorConfigOverride;
import io.github.ktlint.core.rule.engine.api.EditorConfigPropertyNotFoundException;
import io.github.ktlint.core.rule.engine.api.EditorConfigPropertyRegistry;
import io.github.ktlint.core.rule.engine.api.KtLintParseException;
import io.github.ktlint.core.rule.engine.api.KtLintRuleEngine;
import io.github.ktlint.core.rule.engine.api.LintError;
import io.github.ktlint.core.rule.engine.core.api.AutocorrectDecision;
import io.github.ktlint.core.rule.engine.core.api.RuleV2Provider;
import io.github.ktlint.core.rule.engine.core.api.editorconfig.EditorConfigProperty;

import kotlin.Pair;
import kotlin.Unit;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;

public final class Ktlint2EngineFactory implements KtlintEngineFactory {
    @Override
    public String ruleSetProviderService() {
        return RuleSetV2Provider.class.getName();
    }

    @Override
    public KtlintEngineResult create(Map<String, String> editorConfigOverrides) {
        List<EngineDiagnostic> diagnostics = new ArrayList<>();
        Set<RuleV2Provider> ruleProviders = loadRuleProviders();
        EditorConfigPropertyRegistry registry = new EditorConfigPropertyRegistry(ruleProviders);

        List<Pair<EditorConfigProperty<?>, String>> overrides = new ArrayList<>();
        editorConfigOverrides.forEach(
                (name, value) -> {
                    EditorConfigProperty<?> property;
                    try {
                        property = registry.find(name);
                    } catch (EditorConfigPropertyNotFoundException e) {
                        diagnostics.add(new EngineDiagnostic(name, "No loaded rule declares this .editorconfig property"));
                        return;
                    }
                    if (property.getType().parse(value).isValid()) {
                        overrides.add(new Pair<>(property, value));
                    } else {
                        diagnostics.add(new EngineDiagnostic(name, "Invalid value '" + value + "'"));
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
                        FileSystems.getDefault());
        return new KtlintEngineResult(new Engine(engine), diagnostics);
    }

    /** Like ktlint itself, keeps rules with the same id (ktlint 1.2.0's standard ruleset has two condition-wrapping). */
    private Set<RuleV2Provider> loadRuleProviders() {
        Set<RuleV2Provider> providers = new LinkedHashSet<>();
        for (RuleSetV2Provider ruleSet : ServiceLoader.load(RuleSetV2Provider.class, getClass().getClassLoader())) {
            providers.addAll(ruleSet.getRuleProviders());
        }
        return providers;
    }

    private static LintViolation violation(LintError error) {
        return new LintViolation(error.getLine(), error.getCol(), error.getRuleId().getValue(), error.getDetail());
    }

    private record Engine(KtLintRuleEngine engine) implements KtlintEngine {
        @Override
        public FormatOutcome format(String text, Path path) {
            List<LintViolation> uncorrected = new ArrayList<>();
            try {
                String formatted =
                        engine.format(
                                Code.Companion.fromSnippetWithPath(text, path),
                                true,
                                // Still present after the last of ktlint's format passes.
                                error -> {
                                    uncorrected.add(violation(error));
                                    return Unit.INSTANCE;
                                },
                                error -> {
                                    if (!error.getCanBeAutoCorrected()) uncorrected.add(violation(error));
                                    return AutocorrectDecision.ALLOW_AUTOCORRECT;
                                });
                return new FormatOutcome(formatted, uncorrected);
            } catch (KtLintParseException e) {
                throw new KtlintEngineException(e.getMessage(), e);
            }
        }
    }
}
