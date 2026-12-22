package io.github.jmatsu.dprint.ktlint.engine.api;

import java.util.List;

/**
 * @param uncorrected violations ktlint reported but did not autocorrect
 */
public record FormatOutcome(String text, List<LintViolation> uncorrected) {}
