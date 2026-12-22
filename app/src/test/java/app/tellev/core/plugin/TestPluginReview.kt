package app.tellev.core.plugin

/** Existing functional tests simulate the user accepting the initial proposal. */
internal class TestPluginReview : PluginGrantReview() {
    override suspend fun decide(proposals: List<GrantProposal>) =
        proposals.associate { it.manifest.id to it.permissions }
}
