package io.github.jmatsu.dprint.ktlint.engine.api;

public record LintViolation(int line, int column, String ruleId, String detail) {}
