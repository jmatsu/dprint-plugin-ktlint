package io.github.jmatsu.dprint.ktlint.engine.api;

import java.util.List;

public record KtlintEngineResult(KtlintEngine engine, List<EngineDiagnostic> diagnostics) {}
