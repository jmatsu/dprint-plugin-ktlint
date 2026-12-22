package io.github.jmatsu.dprint.ktlint.engine.api;

import java.util.Map;

/** Implemented once per ktlint major version and discovered with {@link java.util.ServiceLoader} in the engine class loader. */
public interface KtlintEngineFactory {
    /**
     * Builds an engine from every ruleset visible to this factory's class loader.
     *
     * @param editorConfigOverrides {@code .editorconfig} property names to values, taking precedence over {@code .editorconfig} files
     */
    KtlintEngineResult create(Map<String, String> editorConfigOverrides);

    /** The service a ruleset jar must declare for this ktlint version. */
    String ruleSetProviderService();
}
