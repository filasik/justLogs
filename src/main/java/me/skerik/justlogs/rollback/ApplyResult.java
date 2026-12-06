package me.skerik.justlogs.rollback;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** Outcome of applying a plan: things changed, things that could not be changed, chunks worked on. */
public record ApplyResult(int changed, int skipped, int chunks, @Nullable List<Long> appliedRowIds) {
    public ApplyResult(int changed, int skipped, int chunks) {
        this(changed, skipped, chunks, null);
    }
}
