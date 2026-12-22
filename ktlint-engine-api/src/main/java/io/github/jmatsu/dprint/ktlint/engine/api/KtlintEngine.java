package io.github.jmatsu.dprint.ktlint.engine.api;

import java.nio.file.Path;

/** Must be safe for concurrent use. */
public interface KtlintEngine {
    /**
     * Autocorrects everything it can in a single call, collecting what could not be corrected from ktlint's format callback, as Spotless
     * does, rather than linting the result again.
     *
     * @param path used to find {@code .editorconfig} files and to tell scripts ({@code .kts}) apart
     * @throws KtlintEngineException when the code cannot be parsed
     */
    FormatOutcome format(String text, Path path);
}
