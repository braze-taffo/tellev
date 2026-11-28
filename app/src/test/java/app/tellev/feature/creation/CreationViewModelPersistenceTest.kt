package app.tellev.feature.creation

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import app.tellev.core.provider.GenerateChunk
import app.tellev.core.provider.GenerateRequest
import app.tellev.core.provider.ProviderAdapter
import app.tellev.core.provider.ProviderCapability
import app.tellev.core.provider.ProviderConfig
import app.tellev.core.provider.ProviderModel
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.provider.ProviderStatus
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.CharacterImporter
import app.tellev.core.storage.FileStDataStore
import app.tellev.core.storage.StDirectoryLayout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

@OptIn(ExperimentalCoroutinesApi::class)
class CreationViewModelPersistenceTest {
    @Test
    fun rapidCardEditsOnlyWriteTheLatestDraftAfterTheQuietPeriod() = runTest {
        withDraft {
            vm.persistDebounceMs = 40
            repeat(20) { index ->
                vm.editCard { it.copy(name = "edit $index") }
                advanceTimeBy(10)
            }
            advanceTimeBy(29)
            runCurrent()
            assertTrue(directory.resolve("$id.json").toFile().readText().contains("\"name\":\"initial\""))

            advanceTimeBy(1)
            runCurrent()
            vm.state.first { state -> state.sessions.any { it.id == id && it.cardName == "edit 19" } }
            assertEquals("edit 19", repository.load(id).card.name)
        }
    }

    @Test
    fun exportFlushesAnEditBeforeReturningBytes() = runTest {
        withDraft {
            vm.editCard { it.copy(name = "exported") }
            val bytes = vm.exportCharacter(CharacterExportFormat.Json)
            assertEquals("exported", CharacterImporter().importFromJson(bytes.decodeToString()).name)
            assertEquals("exported", repository.load(id).card.name)
        }
    }

    @Test
    fun savingAnArtifactKeepsTheLatestDraftAndItsSavedId() = runTest {
        withDraft {
            vm.editCard { it.copy(name = "saved") }
            val savedId = CompletableDeferred<String>()
            vm.saveArtifact { _, artifactId -> savedId.complete(artifactId) }
            val artifact = savedId.await()
            advanceTimeBy(vm.persistDebounceMs + 1)
            assertEquals("saved", store.readCharacter(artifact).name)
            assertEquals("saved", repository.load(id).card.name)
            assertEquals(artifact, repository.load(id).savedArtifactId)
        }
    }

    @Test
    fun closeFlushesBeforeAnImmediateReopen() = runTest {
        withDraft {
            vm.editCard { it.copy(name = "closed") }
            vm.close()
            assertNull(vm.state.value.current)
            vm.open(id).join()
            assertEquals("closed", vm.state.value.current?.card?.name)
            assertEquals("closed", repository.load(id).card.name)
        }
    }

    @Test
    fun clearingTheViewModelFlushesThePendingEdit() = runTest {
        withDraft {
            vm.editCard { it.copy(name = "cleared") }
            models.clear()
            withContext(Dispatchers.IO) {
                withTimeout(5_000) {
                    while (repository.load(id).card.name != "cleared") delay(10)
                }
            }
        }
    }

    @Test
    fun stoppingExtractionPersistsTheVerifiedChunkAndResumeCursor() = runTest {
        val quote = "潮港的城门在涨潮时关闭。"
        val secondChunk = CompletableDeferred<Unit>()
        val provider = object : ProviderAdapter {
            override val id = "openai-compatible"
            override val displayName = "Extraction fixture"
            override val capabilities = setOf(ProviderCapability.Chat)
            private var calls = 0
            override suspend fun checkStatus(config: ProviderConfig) = ProviderStatus(true, "ok")
            override suspend fun listModels(config: ProviderConfig): List<ProviderModel> = emptyList()
            override fun streamGenerate(config: ProviderConfig, request: GenerateRequest) = flow {
                if (++calls == 1) {
                    emit(GenerateChunk.Completed(
                        """{"assistant_message":"已提炼","world_name":"潮港","lore":[
                            {"title":"潮港城门","keys":["潮港"],"content":"$quote","sourceQuote":"$quote"}
                        ]}""",
                    ))
                } else {
                    secondChunk.complete(Unit)
                    awaitCancellation()
                }
            }
        }
        withDraft(ProviderRegistry(listOf(provider))) {
            vm.setSource("原文", quote.repeat(800))
            vm.state.first { !it.busy && it.current?.sourceLength != 0 }
            vm.extractSource()
            secondChunk.await()
            val cursor = vm.state.value.current!!.sourceCursor
            assertTrue(cursor > 0)
            assertEquals("潮港城门", vm.state.value.current!!.lore.single().title)

            vm.cancelGeneration()
            vm.state.first { !it.busy }
            val saved = repository.load(id)
            assertEquals(cursor, saved.sourceCursor)
            assertEquals(quote, saved.lore.single().sourceQuote)
        }
    }

    private class DraftFixture(
        val vm: CreationViewModel,
        val repository: CreationRepository,
        val store: FileStDataStore,
        val models: ViewModelStore,
        val directory: Path,
        val id: String,
    )

    private suspend fun TestScope.withDraft(
        providers: ProviderRegistry = ProviderRegistry(emptyList()),
        test: suspend DraftFixture.() -> Unit,
    ) {
        val root = Files.createTempDirectory("creation-persistence-")
        val models = ViewModelStore()
        var scopeJob: Job? = null
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val store = FileStDataStore(StDirectoryLayout.fromRoot(root))
            store.bootstrap()
            val directory = root.resolve("drafts")
            val repository = CreationRepository(directory.toFile())
            val vm = CreationViewModel(repository, store, NoSecrets, providers)
            models.put("creation", vm)
            scopeJob = vm.viewModelScope.coroutineContext.job
            vm.persistDebounceMs = 60_000
            vm.start(CreationKind.Character)
            vm.editCard { it.copy(name = "initial") }
            vm.flushPendingPersist()
            DraftFixture(vm, repository, store, models, directory, vm.state.value.current!!.id).test()
            vm.flushPendingPersist()
        } finally {
            models.clear()
            scopeJob?.join()
            Dispatchers.resetMain()
            root.toFile().deleteRecursively()
        }
    }

    private object NoSecrets : SecretStore {
        override suspend fun putSecret(id: String, value: String) = Unit
        override suspend fun readSecret(id: String): String? = null
        override suspend fun deleteSecret(id: String) = Unit
        override suspend fun listSecretIds(): List<String> = emptyList()
    }
}
