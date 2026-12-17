package dev.nova.finder.addon

/** Addon-lane fallback: preserve the last accepted pool without coupling lanes. */
object ColdSpare {
    fun install(ctx: android.content.Context, pool: AddonPool) {
        // AddonPool loads its own last-good file during construction. This hook keeps
        // orchestration symmetric with the server lane and is intentionally cheap.
    }
}
