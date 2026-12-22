package io.github.jmatsu.dprint.ktlint.engine.api;

/**
 * @param subject the {@code .editorconfig} property name the problem is about, or {@link #RULESETS}
 */
public record EngineDiagnostic(String subject, String message) {
    public static final String RULESETS = "rulesets";
}
