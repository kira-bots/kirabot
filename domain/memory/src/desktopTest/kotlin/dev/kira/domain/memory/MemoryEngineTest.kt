package dev.kira.domain.memory

import dev.kira.agent.memory.Int8Quantizer
import dev.kira.agent.memory.QuantizedVector
import dev.kira.agent.memory.VectorHit
import dev.kira.agent.memory.VectorSearchBackend

import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.KiraError
import dev.kira.core.model.MemoryScope
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.CapabilitySet
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferencePort
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.providers.ResolvedRoute
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.StrictJsonSchema
import dev.kira.domain.providers.TokenUsage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Memory store, space isolation, transactional forget, extraction anti-invention, int8 vectors and hybrid RRF (T-R1-MEM-01..04). */
class MemoryEngineTest {
    @Test fun extractionEnforcesQuoteVerificationSensitivityCredentialsAndSupersession() = runTest {
        val dir = Files.createTempDirectory("kira-mem-test").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val service = MemoryService(store)
            val processor = MemoryExtractionProcessor(store, service)

            val turns = listOf(
                UserTurnSample("m1", "I prefer green tea over coffee and my API key is sk-live1234567890abcdef"),
                UserTurnSample("m2", "I was diagnosed with mild asthma last year"),
            )
            val candidates = listOf(
                // Valid normal preference
                ExtractionCandidate("ADD", "preference", "user", "drink", "green tea", quote = "prefer green tea", confidence = 0.95),
                // Invented quote (not in user messages!) -> rejected
                ExtractionCandidate("ADD", "fact", "user", "pet", "golden retriever", quote = "my golden retriever", confidence = 0.99),
                // Credential -> blocked
                ExtractionCandidate("ADD", "fact", "user", "key", "sk-live1234567890abcdef", quote = "sk-live1234567890abcdef", confidence = 0.95),
                // Sensitive health fact -> must become pending_confirmation, never active
                ExtractionCandidate("ADD", "fact", "user", "health", "mild asthma", quote = "mild asthma", sensitivity = "sensitive", confidence = 0.90),
            )

            val outcomes = processor.processCandidates(spaceId, turns, candidates)
            val applied = outcomes.filterIsInstance<ExtractionOutcome.Applied>()
            val rejected = outcomes.filterIsInstance<ExtractionOutcome.Rejected>()
            assertEquals(2, applied.size)
            assertEquals(2, rejected.size)
            assertTrue(rejected.any { it.reason == "unverified_quote" })
            assertTrue(rejected.any { it.reason == "credential_blocked" })

            val active = service.listActive(spaceId)
            assertEquals(1, active.size)
            assertEquals("green tea", active.single().valueText)

            val pending = service.listPendingConfirmation(spaceId)
            assertEquals(1, pending.size)
            assertEquals("mild asthma", pending.single().valueText)

            // Contradiction: user now prefers espresso -> SUPERSEDE preserves old history
            val turn3 = listOf(UserTurnSample("m3", "Actually I switched to espresso now"))
            val supersedeOutcome = processor.processCandidates(
                spaceId,
                turn3,
                listOf(ExtractionCandidate("SUPERSEDE", "preference", "user", "drink", "espresso", quote = "switched to espresso", confidence = 0.92)),
            )
            assertEquals(1, supersedeOutcome.filterIsInstance<ExtractionOutcome.Applied>().size)
            val activeAfter = service.listActive(spaceId)
            assertEquals(1, activeAfter.size)
            assertEquals("espresso", activeAfter.single().valueText)
            assertEquals("superseded", store.memories.get(active.single().id)!!.status)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    /** #94: extraction in an isolated Space replaced a personal fact and made the new value visible everywhere. */
    @Test fun aOneDigitNumberGroundsAValueAndATimeUnitDoesNotHaveToBeQuoted() = runTest {
        val dir = Files.createTempDirectory("kira-mem-test").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val processor = MemoryExtractionProcessor(store, MemoryService(store))
            val turns = listOf(UserTurnSample("m1", "I wake up at 6 every morning."))
            assertNotNull(processor.verifyQuote("I wake up at 6 every morning", "6 AM", turns))
            assertNotNull(processor.verifyQuote("I wake up at 6 every morning", "6", turns))
            // A number the user did not say, or only inside a larger one, still grounds nothing.
            assertNull(processor.verifyQuote("I wake up at 6 every morning", "7 AM", turns))
            val sixteen = listOf(UserTurnSample("m2", "My son is in grade 16 of the club"))
            assertNull(processor.verifyQuote("in grade 16 of the club", "6", sixteen))
            assertNull(processor.verifyQuote("I wake up at 6 every morning", "AM", turns))
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun aSecondSiblingOrAnEmployerIsANewMemoryButACityStillConflicts() = runTest {
        val dir = Files.createTempDirectory("kira-mem-test").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val service = MemoryService(store)
            val processor = MemoryExtractionProcessor(store, service)
            val turns = listOf(
                UserTurnSample("m1", "My younger sister is called Salma."),
                UserTurnSample("m2", "My brother Khaled works as a dentist."),
                UserTurnSample("m3", "I work as an architect."),
                UserTurnSample("m4", "I work at Aramco."),
                UserTurnSample("m5", "I live in Cairo."),
                UserTurnSample("m6", "I live in Giza."),
            )
            fun add(predicate: String, value: String, quote: String, display: String) = processor.processCandidates(
                spaceId, turns, listOf(ExtractionCandidate("ADD", "fact", "user", predicate, value, displayText = display, quote = quote, confidence = 0.9)),
            )
            add("sibling", "Salma", "My younger sister is called Salma", "User's younger sister is named Salma.")
            add("sibling", "Khaled, dentist", "My brother Khaled works as a dentist", "User's brother Khaled works as a dentist.")
            add("occupation", "architect", "I work as an architect", "User works as an architect.")
            add("occupation", "Aramco", "I work at Aramco", "Works at Aramco.")
            add("lives in", "Cairo", "I live in Cairo", "User lives in Cairo.")
            add("lives in", "Giza", "I live in Giza", "User lives in Giza.")

            val active = service.listActive(spaceId)
            assertEquals(setOf("Salma", "Khaled, dentist", "architect", "Aramco", "Cairo"), active.map { it.valueText }.toSet())
            assertEquals("employer", active.single { it.valueText == "Aramco" }.predicate)
            // A different value for a single-valued fact is still held for the user to confirm, never kept beside it.
            val pending = service.listPendingConfirmation(spaceId)
            assertEquals(listOf("Giza"), pending.map { it.valueText })
            // A job "in a company" stays the occupation; where someone grew up is their origin, not where they live.
            assertEquals("employer", PredicateCanonicalizer.refinedPredicate("occupation", "بنك مصر", "Works at بنك مصر."))
            assertEquals("occupation", PredicateCanonicalizer.refinedPredicate("occupation", "accountant", "Works as an accountant in a company."))
            assertEquals("employer", PredicateCanonicalizer.refinedPredicate("job", "Aramco", "يعمل في شركة أرامكو"))
            assertEquals("origin", PredicateCanonicalizer.refinedPredicate("location", "بني سويف", "User is from بني سويف."))
            assertEquals("origin", PredicateCanonicalizer.refinedPredicate("lives in", "بني سويف", "المستخدم متربي في بني سويف"))
            assertEquals("lives in", PredicateCanonicalizer.refinedPredicate("lives in", "Giza", "User lives in Giza."))
            // A yes/no value takes the fact's sentence, grounded in the quote like any value.
            val yes = listOf(UserTurnSample("y1", "I am vegetarian."), UserTurnSample("y2", "أنا بشجع الإسماعيلي."))
            val diet = processor.processCandidates(spaceId, yes, listOf(
                ExtractionCandidate("ADD", "fact", "Dietary Preference", "is vegetarian", "true", displayText = "User is vegetarian.", quote = "I am vegetarian.", confidence = 0.9),
                ExtractionCandidate("ADD", "preference", "فريق كرة القدم المفضل", "شجع", "نعم", displayText = "المستخدم يشجع الإسماعيلي.", quote = "أنا بشجع الإسماعيلي.", confidence = 0.9),
                // A sentence the quote does not ground is still rejected.
                ExtractionCandidate("ADD", "fact", "user", "owns", "yes", displayText = "User owns a sailing boat.", quote = "I am vegetarian.", confidence = 0.9),
            ))
            assertEquals(2, diet.filterIsInstance<ExtractionOutcome.Applied>().size)
            assertEquals("unverified_quote", diet.filterIsInstance<ExtractionOutcome.Rejected>().single().reason)
            // A job filed under "works as" that names a workplace is the employer, and the model's target of the job it
            // would replace is not honoured across attributes.
            val job = turns.first { it.messageId == "m3" }
            val architect = service.listActive(spaceId).single { it.valueText == "architect" }
            processor.processCandidates(spaceId, listOf(job, UserTurnSample("m7", "I work at Vodafone.")), listOf(
                ExtractionCandidate("SUPERSEDE", "fact", "user", "works as", "Vodafone", displayText = "Works at Vodafone.", quote = "I work at Vodafone", confidence = 0.95, targetMemoryId = architect.id),
            ))
            assertEquals(MemoryStatus.ACTIVE.wire, store.memories.get(architect.id)!!.status)
            assertTrue(service.listActive(spaceId).any { it.valueText == "Vodafone" && it.predicate == "employer" })
            // The same sibling stated again confirms the memory instead of adding a copy.
            add("sibling", "Salma", "My younger sister is called Salma", "User's younger sister is named Salma.")
            assertEquals(1, service.listActive(spaceId).count { it.valueText == "Salma" })
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun extractionInAnIsolatedSpaceNeverChangesAPersonalMemory() = runTest {
        val dir = Files.createTempDirectory("kira-mem-iso-extract").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val sharedSpace = SpaceId(store.spaces.list().first().id)
            val isolatedSpace = SpaceId(store.spaces.create("Clinic", MemoryScope.ISOLATED.wire).id)
            val service = MemoryService(store)
            val processor = MemoryExtractionProcessor(store, service)
            val paris = (service.saveExplicit(sharedSpace, MemoryType.FACT, "user", "home city", "Paris") as Outcome.Success).value
            val turn = listOf(UserTurnSample("i1", "I moved to Lyon last month"))

            // Same subject and predicate, no target: the personal fact is not this Space's to replace.
            processor.processCandidates(isolatedSpace, turn,
                listOf(ExtractionCandidate("SUPERSEDE", "fact", "user", "home city", "Lyon", quote = "moved to Lyon", confidence = 0.93)))
            // A target id the model names outside the Space is not honoured either.
            processor.processCandidates(isolatedSpace, turn,
                listOf(ExtractionCandidate("SUPERSEDE", "fact", "user", "home city", "Lyon", quote = "moved to Lyon", confidence = 0.93,
                    targetMemoryId = paris.id)))

            assertEquals(MemoryStatus.ACTIVE.wire, store.memories.get(paris.id)!!.status)
            assertEquals("Paris", store.memories.get(paris.id)!!.value_text)
            assertEquals(listOf("Paris"), service.listActive(sharedSpace).map { it.valueText }, "nothing from the Clinic reaches shared Spaces")
            assertTrue(service.listActive(isolatedSpace).all { it.valueText == "Lyon" })

            // In the shared Space the same update still replaces the fact.
            processor.processCandidates(sharedSpace, listOf(UserTurnSample("s1", "I moved to Lyon last month")),
                listOf(ExtractionCandidate("SUPERSEDE", "fact", "user", "home city", "Lyon", quote = "moved to Lyon", confidence = 0.93)))
            assertEquals(MemoryStatus.SUPERSEDED.wire, store.memories.get(paris.id)!!.status)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun confirmingAConflictingValueRetiresTheOneItReplaces() = runTest {
        val dir = Files.createTempDirectory("kira-mem-confirm-conflict").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val space = SpaceId(store.spaces.list().first().id)
            val service = MemoryService(store)
            val processor = MemoryExtractionProcessor(store, service)
            val paris = (service.saveExplicit(space, MemoryType.FACT, "user", "home city", "Paris") as Outcome.Success).value

            // A different value for a fact the user stated themselves waits for confirmation.
            processor.processCandidates(space, listOf(UserTurnSample("c1", "I live in Lyon")),
                listOf(ExtractionCandidate("ADD", "fact", "user", "home city", "Lyon", quote = "live in Lyon", confidence = 0.93)))
            val lyon = service.listPendingConfirmation(space).single { it.valueText == "Lyon" }
            assertEquals(listOf("Paris"), service.listActive(space).map { it.valueText })

            assertIs<Outcome.Success<MemoryItem>>(service.confirm(lyon.id))
            assertEquals(listOf("Lyon"), service.listActive(space).map { it.valueText }, "exactly one active value")
            val retired = store.memories.get(paris.id)!!
            assertEquals(MemoryStatus.SUPERSEDED.wire, retired.status)
            assertEquals(lyon.id, retired.superseded_by, "the old value stays as linked history")

            // Confirming again changes nothing; a superseded memory is never brought back.
            assertIs<Outcome.Success<MemoryItem>>(service.confirm(lyon.id))
            assertIs<Outcome.Failure>(service.confirm(paris.id))
            assertEquals(listOf("Lyon"), service.listActive(space).map { it.valueText })

            // A stale card: the value it would replace was changed meanwhile, so confirming it is refused and the
            // newer value stays the only active one.
            processor.processCandidates(space, listOf(UserTurnSample("c2", "I live in Cairo")),
                listOf(ExtractionCandidate("ADD", "fact", "user", "home city", "Cairo", quote = "live in Cairo", confidence = 0.93)))
            val cairo = service.listPendingConfirmation(space).single { it.valueText == "Cairo" }
            store.memories.supersede(lyon.id, "Tunis", "Tunis", confidence = 1.0, byActor = "user")
            assertIs<Outcome.Failure>(service.confirm(cairo.id))
            assertEquals(MemoryStatus.SUPERSEDED.wire, store.memories.get(cairo.id)!!.status)
            assertEquals(listOf("Tunis"), service.listActive(space).map { it.valueText })
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun spaceIsolationHybridSearchInt8VectorsAndTransactionalForgetWork() = runTest {
        val dir = Files.createTempDirectory("kira-mem-iso-test").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val sharedSpace = SpaceId(store.spaces.list().first().id)
            val isolatedSpace = SpaceId(store.spaces.create("Work Secret", MemoryScope.ISOLATED.wire).id)
            val service = MemoryService(store)

            val mShared = (service.saveExplicit(sharedSpace, MemoryType.PREFERENCE, "user", "city", "القاهرة", "يعيش في القاهرة", language = "ar", pinned = true) as Outcome.Success).value
            val mIsolated = (service.saveExplicit(isolatedSpace, MemoryType.PROJECT, "project", "codename", "Apollo", "Project Apollo deadline") as Outcome.Success).value

            // Isolated space NEVER sees shared personal memories, and shared space NEVER sees isolated memories
            assertEquals(listOf(mIsolated.id), service.listActive(isolatedSpace).map { it.id })
            assertEquals(listOf(mShared.id), service.listActive(sharedSpace).map { it.id })

            // Store quantized int8 embedding and run hybrid RRF search with Arabic normalization
            val vec = FloatArray(16) { if (it == 0) 1.0f else 0.0f }
            val q = Int8Quantizer.quantize(vec)
            store.memories.upsertEmbedding("memory", mShared.id, "emb-1", 16, q.scale, q.bytes, "h1")

            val retriever = HybridRetriever(store, service, VectorIndex(store))
            val hits = retriever.retrieve(sharedSpace, query = "القاهره", queryEmbedding = "emb-1" to vec)
            assertEquals(1, hits.size)
            assertEquals(mShared.id, hits.single().item.id)
            assertTrue((hits.single().vectorScore ?: 0f) > 0.99f)

            // Profile block & context assembly & grounding check
            val profile = ProfileBlockBuilder.build(service.listActive(sharedSpace))
            assertTrue("[m:${mShared.id}]" in profile)
            assertTrue(GroundingChecker.hasUngroundedRecallClaim("You told me you live in Cairo."))
            assertFalse(GroundingChecker.hasUngroundedRecallClaim("You told me [m:${mShared.id}] you live in Cairo."))

            // A citation stays only when its memory exists and shares a word with the claim it follows.
            val memories = mapOf(
                "trip" to "lisbon trip duration four days I'm planning a four-day trip to Lisbon in March with my partner.",
                "diet" to "user diet نباتي أنا نباتي",
            )
            fun cite(reply: String) = GroundingChecker.withoutUnsupportedCitations(reply) { memories[it] }
            assertEquals("You're visiting Lisbon in March [m:trip].", cite("You're visiting Lisbon in March [m:trip]."))
            // The live bench saw this: a diet claim citing the trip memory.
            assertEquals("Yes, you follow a vegetarian diet.", cite("Yes, you follow a vegetarian diet [m:trip]."))
            assertEquals(
                "You're going to Lisbon. [m:trip] You follow a vegetarian diet.",
                cite("You're going to Lisbon. [m:trip] You follow a vegetarian diet. [m:trip]"),
            )
            assertEquals("A four-day trip [m:trip]", cite("A four-day trip [m:trip][m:diet]"))
            assertEquals("A four-day trip [m:trip]", cite("A four-day trip [m:trip] [m:diet]"))
            assertEquals("A trip to Lisbon.", cite("A trip to Lisbon [m:tripX]."))
            assertEquals("أنت نباتي [m:diet]", cite("أنت نباتي [m:diet]"))
            assertEquals("أنت تحب السفر", cite("أنت تحب السفر [m:diet]"))

            // Transactional forget removes item, FTS row, embedding, and logs content-free deletion_log
            // First verify space-scoped forget rejects cross-space deletion from isolatedSpace (Issue #14)
            val deniedCrossSpace = service.forget(isolatedSpace, mShared.id)
            assertIs<Outcome.Failure>(deniedCrossSpace)
            assertIs<KiraError.Policy>(deniedCrossSpace.error)
            assertEquals(1, service.listActive(sharedSpace).size)

            assertIs<Outcome.Success<Boolean>>(service.forget(sharedSpace, mShared.id))
            assertTrue(service.listActive(sharedSpace).isEmpty())
            assertTrue(retriever.retrieve(sharedSpace, query = "القاهره", queryEmbedding = "emb-1" to vec).isEmpty())
            assertTrue(store.memories.listEmbeddings("memory", "emb-1").isEmpty())
            assertEquals(1, store.memories.deletionRecords(mShared.id).size)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun isolationFailsClosedAndRetrievalNeverCrossesIntoIsolatedSpaces() = runTest {
        val dir = Files.createTempDirectory("kira-mem-failclosed").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val sharedSpace = SpaceId(store.spaces.list().first().id)
            val isolatedSpace = SpaceId(store.spaces.create("Clinic", MemoryScope.ISOLATED.wire).id)
            val service = MemoryService(store)

            // Issue #35: only a space row that says "shared" reads personal memory; unknown spaces fail closed.
            assertFalse(MemoryIsolation.isIsolated(store, sharedSpace))
            assertTrue(MemoryIsolation.isIsolated(store, isolatedSpace))
            assertTrue(MemoryIsolation.isIsolated(store, SpaceId("no-such-space")))
            assertTrue(service.isIsolated(SpaceId("no-such-space")))

            val personal = (service.saveExplicit(sharedSpace, MemoryType.CONTEXT, "user", "trip", "Aswan in March", "Planning a trip to Aswan in March") as Outcome.Success).value
            val retriever = HybridRetriever(store, service, VectorIndex(store))

            val question = "When is my Aswan trip?"
            // A full sentence needs any-term matching; the default (all terms) stays strict for the search UI.
            assertTrue(retriever.retrieve(sharedSpace, question).isEmpty())
            assertEquals(listOf(personal.id), retriever.retrieve(sharedSpace, question, matchAnyTerm = true).map { it.item.id })
            assertTrue(retriever.retrieve(isolatedSpace, question, matchAnyTerm = true).isEmpty())
            // The source quote is searchable: the extracted value kept "four-day" and dropped the month the user said.
            val trip = MemoryExtractionProcessor(store, service).processCandidates(
                sharedSpace,
                listOf(UserTurnSample("m-trip", "I'm planning a four-day trip to Lisbon in March with my partner.")),
                listOf(ExtractionCandidate("ADD", "context", "trip to lisbon", "duration", "four-day", quote = "planning a four-day trip to Lisbon in March", confidence = 0.9)),
            ).filterIsInstance<ExtractionOutcome.Applied>().single().memory
            assertTrue(trip.id in retriever.retrieve(sharedSpace, "Which city am I planning to visit in March?", matchAnyTerm = true).map { it.item.id })
            // A word also finds its longer forms: the live bench asked about a "diet" stored as a dietary preference.
            val diet = (service.saveExplicit(sharedSpace, MemoryType.PREFERENCE, "dietary preference", "is", "vegetarian", "I'm vegetarian, by the way.") as Outcome.Success).value
            assertEquals(listOf(diet.id), retriever.retrieve(sharedSpace, "Do I follow any particular diet?", matchAnyTerm = true).map { it.item.id })
            assertTrue(retriever.retrieve(SpaceId("no-such-space"), question, matchAnyTerm = true).isEmpty())
            assertTrue(store.memories.listVisible(isolatedSpace.value, service.isIsolated(isolatedSpace), MemoryStatus.ACTIVE.wire).isEmpty())
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun automaticExtractorRejectsUngroundedQuotesEscalatesSensitivityAndCanonicalizesPredicates() = runTest {
        val dir = Files.createTempDirectory("kira-mem-auto-test").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val service = MemoryService(store)
            val processor = MemoryExtractionProcessor(store, service)

            // Scripted Fast model emitting EN + Arabic candidates including an ungrounded fabrication,
            // a mislabelled sensitive medical fact (model claims "normal"), and a paraphrase contradiction
            val responses = ArrayDeque<String>()
            responses.addLast(
                """{"candidates":[
                  {"op":"ADD","type":"fact","subject":"user","predicate":"lives in","value":"Cairo","quote":"I live in Cairo and love coding","language":"en","sensitivity":"normal","confidence":0.95},
                  {"op":"ADD","type":"fact","subject":"user","predicate":"lives in","value":"Paris","quote":"I live","language":"en","sensitivity":"normal","confidence":0.99},
                  {"op":"ADD","type":"fact","subject":"user","predicate":"health","value":"type 2 diabetes","quote":"diagnosed with type 2 diabetes","language":"en","sensitivity":"normal","confidence":0.92},
                  {"op":"ADD","type":"preference","subject":"user","predicate":"language","value":"العربية","quote":"أفضل التحدث باللغة العربية","language":"ar","sensitivity":"normal","confidence":0.90}
                ]}""",
            )
            responses.addLast(
                """{"candidates":[
                  {"op":"SUPERSEDE","type":"fact","subject":"me","predicate":"home city","value":"Alexandria","quote":"I moved to Alexandria this month","language":"en","sensitivity":"normal","confidence":0.94}
                ]}""",
            )

            val fakeInference = object : InferencePort {
                override val dialect = Dialect.OPENAI_RESPONSES
                override suspend fun listModels(account: ProviderAccount) = Outcome.Success(emptyList<dev.kira.domain.providers.RemoteModel>())
                override suspend fun embed(request: dev.kira.domain.providers.EmbedRequest) = Outcome.Failure(KiraError.Policy("unused"))
                override fun stream(request: InferenceRequest) = flow {
                    emit(InferenceEvent.TextDelta(responses.removeFirst()))
                    emit(InferenceEvent.Usage(TokenUsage(10, 0, 0, 20)))
                    emit(InferenceEvent.Completed(StopReason.END_TURN))
                }
            }
            val route = ResolvedRoute(
                route = ProviderRoute(RouteId("r-fast"), ProviderAccountId("a1"), "gpt-4.1-mini", "Fast", ModelRole.FAST, 0, true, createdAt = 0L, updatedAt = 0L),
                account = ProviderAccount(ProviderAccountId("a1"), "OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", false, null, emptyMap(), true, null, 0L, 0L),
                capabilities = CapabilitySet(),
                pricing = null,
            )

            val billed = mutableListOf<dev.kira.domain.providers.BackgroundCall>()
            val extractor = AutomaticMemoryExtractor(fakeInference, processor, service, usageSink = { billed += it })
            val turn1 = listOf(
                UserTurnSample("m1", "I live in Cairo and love coding. I was diagnosed with type 2 diabetes."),
                UserTurnSample("m2", "أفضل التحدث باللغة العربية في العمل"),
            )
            val r1 = assertIs<Outcome.Success<List<ExtractionOutcome>>>(extractor.extractAfterTurn(spaceId, route, turn1)).value

            // "I live" -> "Paris" MUST be rejected as unverified_quote
            val rejected = r1.filterIsInstance<ExtractionOutcome.Rejected>()
            assertEquals(1, rejected.size)
            assertEquals("unverified_quote", rejected.single().reason)
            assertEquals("Paris", rejected.single().candidate.value)

            // Diabetes was labelled "normal" by the model, yet independent SensitivityClassifier MUST force pending_confirmation!
            val pending = service.listPendingConfirmation(spaceId)
            assertEquals(1, pending.size)
            assertEquals("type 2 diabetes", pending.single().valueText)
            assertEquals(MemorySensitivity.SENSITIVE, pending.single().sensitivity)

            // Active memories: Cairo + العربية
            val active1 = service.listActive(spaceId)
            assertEquals(setOf("Cairo", "العربية"), active1.map { it.valueText }.toSet())

            // Turn 2: paraphrase ("home city" / subject="me") MUST supersede ("lives in" / subject="user")!
            val turn2 = listOf(UserTurnSample("m3", "I moved to Alexandria this month"))
            assertIs<Outcome.Success<List<ExtractionOutcome>>>(extractor.extractAfterTurn(spaceId, route, turn2))
            val active2 = service.listActive(spaceId)
            assertEquals(setOf("Alexandria", "العربية"), active2.map { it.valueText }.toSet())
            assertTrue(active2.none { it.valueText == "Cairo" })

            // Each extraction call is billed to the space, with the provider's usage.
            assertEquals(2, billed.size)
            assertTrue(billed.all { it.purpose == AutomaticMemoryExtractor.EXTRACTION_PURPOSE && it.spaceId == spaceId })
            assertTrue(billed.all { it.usage == TokenUsage(10, 0, 0, 20) })
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    /** A Fast model that answers each call from [replies], records each request, and stops with [stop]. */
    private class ScriptedExtractor(private val replies: ArrayDeque<Pair<String, StopReason>>) : InferencePort {
        val requests = mutableListOf<InferenceRequest>()
        override val dialect = Dialect.OPENAI_RESPONSES
        override suspend fun listModels(account: ProviderAccount) = Outcome.Success(emptyList<dev.kira.domain.providers.RemoteModel>())
        override suspend fun embed(request: dev.kira.domain.providers.EmbedRequest) = Outcome.Failure(KiraError.Policy("unused"))
        override fun stream(request: InferenceRequest) = flow {
            requests += request
            val (text, stop) = replies.removeFirst()
            emit(InferenceEvent.TextDelta(text))
            emit(InferenceEvent.Usage(TokenUsage(10, 0, 0, 20)))
            emit(InferenceEvent.Completed(stop))
        }
    }

    private val fastRoute = ResolvedRoute(
        route = ProviderRoute(RouteId("r-fast"), ProviderAccountId("a1"), "gpt-4o-mini", "Fast", ModelRole.FAST, 0, true, createdAt = 0L, updatedAt = 0L),
        account = ProviderAccount(ProviderAccountId("a1"), "OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", false, null, emptyMap(), true, null, 0L, 0L),
        capabilities = CapabilitySet(),
        pricing = null,
    )

    private fun candidate(value: String, quote: String) =
        """{"op":"ADD","type":"preference","subject":"user","predicate":"likes $value","value":"$value","quote":"$quote","language":"en","sensitivity":"normal","confidence":0.95}"""

    @Test fun anExtractionCutOffAtItsLimitKeepsEveryCandidateWrittenInFull() = runTest {
        val dir = Files.createTempDirectory("kira-mem-cut-test").toFile()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test").open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val service = MemoryService(store)
            // The bench's 768-token reply stopped mid-candidate; the two complete ones must still be saved.
            val cut = """{"candidates":[${candidate("hiking", "I really love hiking on weekends")},${candidate("jazz", "jazz is my favourite music")},{"op":"ADD","type":"pref"""
            val port = ScriptedExtractor(ArrayDeque(listOf(cut to StopReason.MAX_TOKENS)))
            val turns = listOf(UserTurnSample("m1", "I really love hiking on weekends, and jazz is my favourite music. Also I like tea."))
            val result = assertIs<Outcome.Success<List<ExtractionOutcome>>>(
                AutomaticMemoryExtractor(port, MemoryExtractionProcessor(store, service), service).extractAfterTurn(spaceId, fastRoute, turns),
            ).value
            assertEquals(2, result.filterIsInstance<ExtractionOutcome.Applied>().size)
            assertEquals(setOf("hiking", "jazz"), service.listActive(spaceId).map { it.valueText }.toSet())
            assertEquals(AutomaticMemoryExtractor.MAX_OUTPUT_TOKENS, port.requests.single().maxOutputTokens)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun searchTermsWrittenPerVarietyOrAsOneListAreBothIndexed() = runTest {
        val dir = Files.createTempDirectory("kira-mem-terms-test").toFile()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test").open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val service = MemoryService(store)
            fun withTerms(value: String, quote: String, terms: String) = candidate(value, quote).dropLast(1) + ""","searchTerms":$terms}"""
            // The schema's shape: one list per variety. The Maghrebi list must reach the index like any other.
            val perVariety = withTerms(
                "hiking", "I really love hiking on weekends",
                """{"en":["hiking","trail"],"msa":["المشي"],"egyptian":["أتمشى"],"gulf":["البر"],"levantine":["هايكنغ"],"maghrebi":["نتسارى","التسارية"],"franco":["atmasha"]}""",
            )
            // A provider that ignores the schema and writes a flat list.
            val flat = withTerms("jazz", "jazz is my favourite music", """["jazz","جاز"," ","jazz"]""")
            val port = ScriptedExtractor(ArrayDeque(listOf("""{"candidates":[$perVariety,$flat]}""" to StopReason.END_TURN)))
            val turns = listOf(UserTurnSample("m1", "I really love hiking on weekends, and jazz is my favourite music."))
            assertIs<Outcome.Success<List<ExtractionOutcome>>>(
                AutomaticMemoryExtractor(port, MemoryExtractionProcessor(store, service), service).extractAfterTurn(spaceId, fastRoute, turns),
            )
            val terms = service.listActive(spaceId).associate { it.valueText to store.memories.searchTerms(it.id).toSet() }
            assertTrue(setOf("نتسارى", "التسارية", "atmasha", "هايكنغ", "trail").all { it in terms.getValue("hiking") }, "hiking terms: ${terms["hiking"]}")
            assertTrue(setOf("jazz", "جاز").all { it in terms.getValue("jazz") }, "jazz terms: ${terms["jazz"]}")
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun theExtractionSchemaIsSentStrict() {
        // A schema OpenAI's strict mode rejects goes out non-strict, and the model may then omit required fields.
        assertTrue(StrictJsonSchema.accepts(AutomaticMemoryExtractor.EXTRACTION_SCHEMA))
    }

    @Test fun anUnreadableExtractionIsAFailureNotAnEmptyResult() = runTest {
        val dir = Files.createTempDirectory("kira-mem-bad-test").toFile()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test").open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val service = MemoryService(store)
            val turns = listOf(UserTurnSample("m1", "I really love hiking on weekends with my friends."))
            for ((reply, stop) in listOf("""{"candidates":[{"op":"ADD","ty""" to StopReason.MAX_TOKENS, "not json at all" to StopReason.END_TURN)) {
                val port = ScriptedExtractor(ArrayDeque(listOf(reply to stop)))
                val extractor = AutomaticMemoryExtractor(port, MemoryExtractionProcessor(store, service), service)
                assertIs<Outcome.Failure>(extractor.extractAfterTurn(spaceId, fastRoute, turns), "reply: $reply")
            }
            // An empty candidate list is still a valid "nothing durable here".
            val empty = ScriptedExtractor(ArrayDeque(listOf("""{"candidates":[]}""" to StopReason.END_TURN)))
            val ok = AutomaticMemoryExtractor(empty, MemoryExtractionProcessor(store, service), service).extractAfterTurn(spaceId, fastRoute, turns)
            assertEquals(Outcome.Success(emptyList()), ok)
            assertTrue(service.listActive(spaceId).isEmpty())
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun aLongUnreadWindowIsReadInSlices() = runTest {
        val dir = Files.createTempDirectory("kira-mem-slice-test").toFile()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test").open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val service = MemoryService(store)
            val turns = (1..20).map { UserTurnSample("m$it", "Planning note number $it for the Lisbon trip with my partner") }
            val port = ScriptedExtractor(ArrayDeque(List(3) { """{"candidates":[]}""" to StopReason.END_TURN }))
            assertIs<Outcome.Success<List<ExtractionOutcome>>>(
                AutomaticMemoryExtractor(port, MemoryExtractionProcessor(store, service), service).extractAfterTurn(spaceId, fastRoute, turns),
            )
            val sent = port.requests.map { r -> (r.messages.single().parts.single() as dev.kira.domain.providers.InferencePart.Text).text.lines().size }
            assertEquals(listOf(8, 8, 4), sent)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    /**
     * Hedged statements wait for the user's confirmation, and a preference for this moment only is not saved and
     * does not replace a lasting one (found by the R1 memory qualification, 2026-12-01). The sentences differ from
     * the live eval set's on purpose.
     */
    @Test fun hedgedStatementsWaitForConfirmationAndMomentaryPreferencesAreNotSaved() = runTest {
        val dir = Files.createTempDirectory("kira-mem-commitment").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val service = MemoryService(store)
            val processor = MemoryExtractionProcessor(store, service)
            fun add(id: String, text: String, type: String, predicate: String, value: String, quote: String) =
                processor.processCandidates(
                    spaceId,
                    listOf(UserTurnSample(id, text)),
                    listOf(ExtractionCandidate("ADD", type, "user", predicate, value, quote = quote, confidence = 0.9)),
                )

            // Hedged in the quote itself, in the rest of the sentence, and in Egyptian and MSA Arabic.
            add("h1", "I'll probably sell my car before the summer.", "fact", "plans", "sell the car", "probably sell my car")
            add("h2", "Thinking of learning the oud, not sure yet.", "fact", "plans", "learn the oud", "learning the oud")
            add("h3", "يمكن أغيّر شغلي السنة الجاية.", "fact", "plans", "شغلي", "أغيّر شغلي السنة الجاية")
            add("h4", "ربما أنتقل إلى عمّان، لست متأكدة بعد.", "fact", "plans", "الانتقال إلى عمان", "أنتقل إلى عمّان")
            val pending = service.listPendingConfirmation(spaceId)
            assertEquals(4, pending.size, "every hedged statement waits for confirmation: $pending")
            assertTrue(service.listActive(spaceId).isEmpty(), "no hedged statement is an active fact")
            assertTrue(pending.all { m -> store.memories.history(m.id).any { it.reason == "uncertain_statement" } }, "each records why it waits")

            // Firm statements, including conditionals and Egyptian "could you", are kept as they were before.
            add("f1", "I work as a nurse at a primary school.", "fact", "job", "nurse", "work as a nurse")
            add("f2", "If I ask for code, always use Kotlin.", "instruction", "code language", "Kotlin", "always use Kotlin")
            add("f3", "ممكن تخلي ردودك قصيرة على طول؟", "preference", "reply length", "قصيرة", "تخلي ردودك قصيرة")
            assertEquals(setOf("nurse", "Kotlin", "قصيرة"), service.listActive(spaceId).map { it.valueText }.toSet())


            // A request for a reminder or note is kept by the reminder or note, never as a memory (live OpenAI
            // qualification 2026-12-05 saved "Reminded to call the bank tomorrow at 9am" as an active fact).
            val requests = listOf(
                add("r1", "Remind me tomorrow at 9am to call the bank.", "commitment", "task", "call the bank", "call the bank"),
                add("r2", "Can you please set a reminder for my dentist appointment on Monday?", "commitment", "appointment", "dentist appointment on Monday", "dentist appointment on Monday"),
                add("r3", "ذكرني بكرة الساعة ٩ اكلم البنك", "commitment", "task", "اكلم البنك", "اكلم البنك"),
                add("r4", "لو سمحت فكرني اشتري عيش", "commitment", "task", "اشتري عيش", "اشتري عيش"),
            )
            requests.forEach { assertEquals("assistant_request", it.filterIsInstance<ExtractionOutcome.Rejected>().single().reason, "$it") }
            // "Remember that…" asks for a memory, and a statement that only mentions reminders is a fact.
            add("r5", "Remember that my bank is CIB.", "fact", "bank", "CIB", "my bank is CIB")
            add("r6", "My mother reminds me to drink water every day.", "fact", "mother habit", "reminds me to drink water", "reminds me to drink water")
            assertTrue(service.listActive(spaceId).map { it.valueText }.containsAll(listOf("CIB", "reminds me to drink water")))

            // A lasting preference stays when the user only wants something else today.
            add("p1", "I always drink mint tea in the evening.", "preference", "drink", "mint tea", "always drink mint tea")
            val momentary = add("p2", "Tonight I just feel like hot chocolate.", "preference", "drink", "hot chocolate", "just feel like hot chocolate")
            assertEquals("momentary", momentary.filterIsInstance<ExtractionOutcome.Rejected>().single().reason)
            val arabic = add("p3", "النهارده بس نفسي في كشري.", "preference", "food", "كشري", "نفسي في كشري")
            assertEquals("momentary", arabic.filterIsInstance<ExtractionOutcome.Rejected>().single().reason)
            val drinks = service.listActive(spaceId).filter { it.predicate == "drink" }
            assertEquals(listOf("mint tea"), drinks.map { it.valueText })
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    /**
     * The model often saves a statement with `memory_save` (pending) during the turn, and extraction then keeps the
     * same statement as an active fact. When the user later corrects it, the pending copy of the old claim stayed in
     * the confirmation queue (memory eval run 46682512319: "User lives in Giza" pending after the move). A newer active
     * memory now settles pending copies of itself and of what it replaced, and nothing else.
     */
    // Live Android run 46803336826: "Please remember ... I am allergic to penicillin" made Gemini call memory_save, which
    // queued the fact for confirmation; extraction then queued the same sensitive fact again, so the user would be asked twice.
    // Live memory eval 47506853726: short Arabic facts never reached extraction, and plain facts were held as sensitive.
    @Test fun shortArabicFactsAreReadAndOrdinaryFactsAreNotSensitive() {
        for (fact in listOf("لوني المفضل الأزرق.", "موبايلي آيفون.", "مراتي اسمها دينا.", "أتحدث العربية والفرنسية.", "بروح الشغل بالأوبر.", "هوايتي القراءة.")) {
            assertTrue(CandidateGate.shouldExtract(listOf(fact), chatIncognito = false, memoryPaused = false), fact)
        }
        for (chat in listOf("شكرا", "تمام كده", "ok thanks", "في البيت")) {
            assertFalse(CandidateGate.shouldExtract(listOf(chat), chatIncognito = false, memoryPaused = false), chat)
        }
        val ordinary = listOf(
            "أسكن في مدينة أسيوط." to "city",
            "أنا شغال في بنك مصر." to "employer",
            "I work as a pharmacist at a hospital." to "job",
            "My brother is a nurse, ممرض في مستشفى." to "brother_job",
        )
        for ((quote, predicate) in ordinary) assertFalse(SensitivityClassifier.isSensitive("user", predicate, quote, quote), quote)
        val sensitive = listOf(
            "عندي حساسية من البيض.", "I was diagnosed with type 2 diabetes.", "My kids go to Futures School.",
            "عليا ديون كتير.", "راتبي ١٠ آلاف.", "والدي في المستشفى بعد عملية جراحية.",
        )
        for (quote in sensitive) assertTrue(SensitivityClassifier.isSensitive("user", "fact", quote, quote), quote)
    }

    @Test fun distinctAttributesDoNotShareAPredicate() {
        fun p(raw: String) = PredicateCanonicalizer.canonicalPredicate(raw)
        assertTrue(p("from") != p("lives in"), "a hometown is not the current city")
        assertEquals(p("grew up in"), p("hometown"))
        assertTrue(p("favorite food") != p("diet"), "a favourite dish is not a diet")
        assertTrue(p("nickname") != p("name"), "a nickname does not replace a name")
        assertEquals(p("lives in"), p("city"))
    }

    @Test fun extractionDoesNotQueueAStatementThatIsAlreadyWaiting() = runTest {
        val dir = Files.createTempDirectory("kira-mem-waiting").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val service = MemoryService(store)
            val processor = MemoryExtractionProcessor(store, service)
            val text = "I am allergic to penicillin."
            fun extract(id: String, sensitivity: String) = processor.processCandidates(
                spaceId,
                listOf(UserTurnSample(id, text)),
                listOf(
                    ExtractionCandidate(
                        "ADD", "fact", "user", "allergy", "penicillin", displayText = "Allergic to penicillin.",
                        quote = "I am allergic to penicillin", confidence = 0.9, sensitivity = sensitivity,
                    ),
                ),
            )

            val fromTool = (
                service.saveFromTool(spaceId, MemoryType.FACT, "user", "allergy", "penicillin", "Allergic to penicillin", sensitivity = MemorySensitivity.SENSITIVE) as Outcome.Success
                ).value
            extract("t1", "sensitive")
            assertEquals(listOf(fromTool.id), service.listPendingConfirmation(spaceId).map { it.id }, "asked once, not twice")

            // A waiting copy the model did not mark sensitive gives way to extraction's sensitive one: the flag is kept.
            val plain = (service.saveFromTool(spaceId, MemoryType.FACT, "user", "allergy", "pollen", "Allergic to pollen") as Outcome.Success).value
            processor.processCandidates(
                spaceId,
                listOf(UserTurnSample("t2", "I am allergic to pollen.")),
                listOf(ExtractionCandidate("ADD", "fact", "user", "allergy", "pollen", displayText = "Allergic to pollen.", quote = "I am allergic to pollen", confidence = 0.9, sensitivity = "sensitive")),
            )
            val pollen = service.listPendingConfirmation(spaceId).single { it.valueText == "pollen" }
            assertEquals(MemorySensitivity.SENSITIVE, pollen.sensitivity)
            assertEquals(MemoryStatus.SUPERSEDED.wire, store.memories.get(plain.id)!!.status)
            assertEquals(2, service.listPendingConfirmation(spaceId).size)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun aNewerActiveMemorySettlesPendingCopiesOfItselfAndOfWhatItReplaced() = runTest {
        val dir = Files.createTempDirectory("kira-mem-settle").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val service = MemoryService(store)
            val processor = MemoryExtractionProcessor(store, service)
            suspend fun toolSave(predicate: String, value: String, display: String) =
                (service.saveFromTool(spaceId, MemoryType.FACT, "user", predicate, value, display) as Outcome.Success).value
            fun extract(id: String, text: String, op: String, value: String, quote: String) =
                processor.processCandidates(
                    spaceId,
                    listOf(UserTurnSample(id, text)),
                    listOf(ExtractionCandidate(op, "fact", "user", "lives in", value, displayText = "User lives in $value.", quote = quote, confidence = 0.9)),
                )

            val giza = toolSave("lives in", "Giza", "User lives in Giza.")
            val sister = toolSave("sister", "Mona", "User's sister is Mona.")
            extract("t1", "I live in Giza.", "ADD", "Giza", "I live in Giza")
            assertEquals(listOf("Giza"), service.listActive(spaceId).map { it.valueText })
            assertEquals(MemoryStatus.SUPERSEDED.wire, store.memories.get(giza.id)!!.status, "the pending copy of the same statement is settled")

            // A hedged plan about the same place is a different claim and keeps waiting.
            extract("t2", "Maybe I'll move to Cairo next year.", "ADD", "Cairo", "move to Cairo")
            val hedged = service.listPendingConfirmation(spaceId).single { it.valueText == "Cairo" }

            // A doubted restatement of the old claim waits for confirmation beside the active fact.
            extract("t2b", "I think I still live in Giza, not sure.", "ADD", "Giza", "I still live in Giza")
            val staleCopy = service.listPendingConfirmation(spaceId).single { it.valueText == "Giza" }
            val alexandriaCopy = toolSave("lives in", "Alexandria", "User has moved to Alexandria.")
            extract("t3", "Actually, I moved to Alexandria last month.", "SUPERSEDE", "Alexandria", "I moved to Alexandria")

            val active = service.listActive(spaceId)
            assertEquals(listOf("Alexandria"), active.map { it.valueText })
            assertEquals(MemoryStatus.SUPERSEDED.wire, store.memories.get(alexandriaCopy.id)!!.status, "the pending copy of the new statement is settled")
            assertEquals(MemoryStatus.SUPERSEDED.wire, store.memories.get(staleCopy.id)!!.status, "a pending copy of the replaced claim is settled")
            assertEquals(active.single().id, store.memories.get(staleCopy.id)!!.superseded_by)
            assertTrue(store.memories.history(staleCopy.id).any { it.reason == "settled_by_newer_memory" })
            assertEquals(
                setOf(sister.id, hedged.id),
                service.listPendingConfirmation(spaceId).map { it.id }.toSet(),
                "unrelated and hedged pending memories still wait for the user",
            )
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    /**
     * T-R1-MEM-04: until 2026-12-01 the app never embedded a memory, so "Who is my boss?" could not find "User's manager
     * is Karim." With an embedding route, [MemoryEmbeddings] embeds active memories once (content-hash cache), embeds the
     * query, and hybrid retrieval matches by meaning. Without one, nothing is sent and search stays keyword-only.
     */
    @Test fun memoryEmbeddingsLetSearchMatchByMeaningOnlyWithAnEmbeddingRoute() = runTest {
        val dir = Files.createTempDirectory("kira-mem-embed").toFile()
        val secrets = InMemorySecretStore()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test").open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val service = MemoryService(store)
            val processor = MemoryExtractionProcessor(store, service)
            // A tiny "meaning" space: one dimension per concept, so only the vector path links "boss" to "manager".
            val concepts = listOf(setOf("chief", "boss", "manager", "supervisor"), setOf("vegetarian", "meat", "dinner"), setOf("live", "alexandria", "home"))
            fun vector(text: String): FloatArray {
                val words = text.lowercase().split(Regex("[^a-z]+"))
                return FloatArray(concepts.size + 1) { i -> if (i < concepts.size) words.count { it in concepts[i] }.toFloat() else 0.1f }
            }
            val embedCalls = mutableListOf<List<String>>()
            val port = object : InferencePort {
                override val dialect = Dialect.OPENAI_RESPONSES
                override suspend fun listModels(account: ProviderAccount) = Outcome.Success(emptyList<dev.kira.domain.providers.RemoteModel>())
                override fun stream(request: InferenceRequest) = flow<InferenceEvent> { }
                override suspend fun embed(request: dev.kira.domain.providers.EmbedRequest): Outcome<dev.kira.domain.providers.EmbedResult> {
                    embedCalls += request.texts
                    return Outcome.Success(dev.kira.domain.providers.EmbedResult(request.texts.map(::vector), request.route.modelId, TokenUsage(7, 0, 0, 0)))
                }
            }
            val accounts = dev.kira.domain.providers.AccountRepository(store, secrets)
            val routes = dev.kira.domain.providers.RouteRepository(store)
            val selector = dev.kira.domain.providers.RouteSelector(accounts, routes, dev.kira.domain.providers.CatalogService(pinnedPublicKey = null))
            val billed = mutableListOf<dev.kira.domain.providers.BackgroundCall>()
            val embeddings = MemoryEmbeddings(
                store,
                EmbeddingService(store, selector, dev.kira.domain.providers.DialectRegistry(listOf(port)), usageSink = { billed += it }),
                service,
            )
            val retriever = HybridRetriever(store, service, VectorIndex(store))
            fun add(id: String, text: String, predicate: String, value: String, display: String) = processor.processCandidates(
                spaceId,
                listOf(UserTurnSample(id, text)),
                listOf(ExtractionCandidate("ADD", "fact", "user", predicate, value, displayText = display, quote = text.trimEnd('.'), confidence = 0.9)),
            )
            add("m1", "My manager is Karim.", "manager", "Karim", "User's manager is Karim.")
            add("m2", "I am vegetarian.", "diet", "vegetarian", "User is vegetarian.")
            fun found(query: String, vector: Pair<String, FloatArray>?) =
                retriever.retrieve(spaceId, query, vector, matchAnyTerm = true).map { it.item.valueText }

            // No embedding route: nothing is sent, and the keyword search cannot link "chief" to "manager". (Since option 2
            // the multilingual concept terms link everyday synonyms such as "boss" without embeddings.)
            assertEquals(Outcome.Success(null), embeddings.sync(spaceId))
            assertEquals(null, embeddings.query("chief", spaceId))
            assertTrue(embedCalls.isEmpty())
            assertFalse("Karim" in found("chief", null))
            assertEquals("Karim", found("Who is my boss?", null).first())

            // With the user's embedding route, active memories are embedded once and the query matches by meaning.
            val account = (accounts.addAccount("OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com", "k") as Outcome.Success).value
            routes.addRoute(account.id, "text-embedding-3-small", role = ModelRole.EMBEDDINGS)
            assertEquals(Outcome.Success("text-embedding-3-small"), embeddings.sync(spaceId))
            assertEquals(setOf("User's manager is Karim.", "User is vegetarian."), embedCalls.single().toSet())
            embeddings.sync(spaceId)
            assertEquals(1, embedCalls.size, "unchanged memories are not embedded again")
            val query = assertNotNull(embeddings.query("chief", spaceId))
            assertEquals("Karim", found("chief", query).first())
            assertFalse("vegetarian" in found("chief", query).take(1))

            // Each embedding call is billed to the space.
            assertEquals(listOf("memory_embedding", "memory_query_embedding"), billed.map { it.purpose })
            assertTrue(billed.all { it.spaceId == spaceId && it.usage == TokenUsage(7, 0, 0, 0) })
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    /**
     * Issue #115: sync snapshots the memories, then waits on the embedding provider. A Forget or an edit that lands
     * during that wait must not be undone when the reply arrives: no vector for the forgotten memory, and none for the
     * edited memory's old text.
     */
    @Test fun aLateEmbeddingReplyNeitherRestoresAForgottenMemoryNorOverwritesAnEditedOne() = runTest {
        val dir = Files.createTempDirectory("kira-mem-late-embed").toFile()
        val secrets = InMemorySecretStore()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test").open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val service = MemoryService(store)
            val processor = MemoryExtractionProcessor(store, service)
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val embedded = mutableListOf<List<String>>()
            val port = object : InferencePort {
                override val dialect = Dialect.OPENAI_RESPONSES
                override suspend fun listModels(account: ProviderAccount) = Outcome.Success(emptyList<dev.kira.domain.providers.RemoteModel>())
                override fun stream(request: InferenceRequest) = flow<InferenceEvent> { }
                override suspend fun embed(request: dev.kira.domain.providers.EmbedRequest): Outcome<dev.kira.domain.providers.EmbedResult> {
                    embedded += request.texts
                    if (embedded.size == 1) { started.complete(Unit); release.await() }
                    return Outcome.Success(dev.kira.domain.providers.EmbedResult(request.texts.map { floatArrayOf(1f, 0.5f) }, request.route.modelId, TokenUsage(1, 0, 0, 0)))
                }
            }
            val accounts = dev.kira.domain.providers.AccountRepository(store, secrets)
            val routes = dev.kira.domain.providers.RouteRepository(store)
            val account = (accounts.addAccount("OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com", "k") as Outcome.Success).value
            routes.addRoute(account.id, "text-embedding-3-small", role = ModelRole.EMBEDDINGS)
            val selector = dev.kira.domain.providers.RouteSelector(accounts, routes, dev.kira.domain.providers.CatalogService(pinnedPublicKey = null))
            val embeddings = MemoryEmbeddings(store, EmbeddingService(store, selector, dev.kira.domain.providers.DialectRegistry(listOf(port))), service)
            fun add(id: String, text: String, predicate: String, value: String, display: String) = processor.processCandidates(
                spaceId,
                listOf(UserTurnSample(id, text)),
                listOf(ExtractionCandidate("ADD", "fact", "user", predicate, value, displayText = display, quote = text.trimEnd('.'), confidence = 0.9)),
            )
            add("m1", "My manager is Karim.", "manager", "Karim", "User's manager is Karim.")
            add("m2", "I am vegetarian.", "diet", "vegetarian", "User is vegetarian.")
            val forgotten = service.listActive(spaceId).single { it.valueText == "Karim" }.id
            val edited = service.listActive(spaceId).single { it.valueText == "vegetarian" }.id
            fun vectors() = store.memories.listEmbeddings("memory", "text-embedding-3-small").associate { it.owner_id to it.content_hash }

            val sync = async { embeddings.sync(spaceId) }
            started.await()
            assertTrue(store.memories.forget(forgotten))
            store.memories.updateValue(edited, "pescatarian", "User is pescatarian.", 0.9)
            release.complete(Unit)
            assertEquals(Outcome.Success("text-embedding-3-small"), sync.await())
            assertEquals(emptyMap(), vectors(), "the late reply stored nothing")

            // The next sync embeds the edited memory's current text, and the forgotten one stays gone.
            embeddings.sync(spaceId)
            assertEquals(setOf(edited), vectors().keys)
            assertTrue(embedded.last().single().startsWith("User is pescatarian."))
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun knowledgeIndexIsolatesSpacesAndMemoryEditBlocksCredentialsAndSupportsPinAndPause() = runTest {
        val dir = Files.createTempDirectory("kira-phase3-mem-test").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceA = SpaceId(store.spaces.list().first().id)
            val spaceB = SpaceId(store.spaces.create("Work", memoryScope = "isolated").id)
            val service = MemoryService(store)
            val knowledge = KnowledgeIndex(store, VectorIndex(store))

            // Space-scoped document indexing and retrieval
            val summary = knowledge.indexDocument(
                spaceId = spaceA,
                docId = "doc-1",
                title = "Handbook.pdf",
                pages = listOf(1 to "Deployment freeze begins every Friday at 16:00 UTC.", 2 to "On-call rotation uses PagerDuty."),
            )
            assertEquals(2, summary.pageCount)
            assertTrue(summary.chunkCount >= 2)

            val hitsA = knowledge.search(spaceA, "When does the deployment freeze start?")
            assertTrue(hitsA.isNotEmpty())
            assertEquals("[doc:Handbook.pdf#p1]", hitsA.first().citationTag)
            assertTrue(knowledge.search(spaceB, "deployment freeze").isEmpty(), "isolated space must not see Space A docs")

            // Memory edit blocks credentials, pin toggles persist, and pause learning persists
            val saved = (service.saveExplicit(spaceA, MemoryType.PREFERENCE, "user", "editor", "Neovim", "User prefers Neovim") as Outcome.Success).value
            val fakeToken = "sk" + "-proj-" + "a1b2c3d4".repeat(3)
            val rejectedEdit = service.edit(spaceA, saved.id, "my token is $fakeToken")
            assertIs<MemoryEdit.Failed>(rejectedEdit)
            assertIs<Outcome.Success<Boolean>>(service.setPinned(spaceA, saved.id, true))
            assertTrue(service.listActive(spaceA).single { it.id == saved.id }.pinned)

            assertFalse(service.isLearningPaused())
            service.setLearningPaused(true)
            assertTrue(service.isLearningPaused())
            service.setLearningPaused(false)
            assertFalse(service.isLearningPaused())
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun chatContextPresetsAndQuantizedAnchorEvictionKeepPrefixAppendOnlyUntilRollover() {
        assertEquals(ChatContextPreset.BALANCED, ChatContextPreset.fromStorage(null))
        assertEquals(ChatContextPreset.BALANCED, ChatContextPreset.fromStorage("unknown"))
        assertEquals(ChatContextPreset.COMPACT, ChatContextPreset.fromStorage("compact"))
        assertEquals(ChatContextPreset.EXTENDED, ChatContextPreset.fromStorage("EXTENDED"))
        assertEquals(ChatContextPreset.FULL, ChatContextPreset.fromStorage("full"))

        val spaceId = SpaceId("sp-1")
        val chatId = dev.kira.core.model.ChatId("c-1")
        fun mkHistory(count: Int): List<dev.kira.core.model.Message> = (0 until count).map { i ->
            dev.kira.core.model.Message(
                id = dev.kira.core.model.MessageId("m$i"),
                spaceId = spaceId,
                chatId = chatId,
                parentId = null,
                branchRootId = null,
                versionOf = null,
                role = if (i % 2 == 0) dev.kira.core.model.MessageRole.USER else dev.kira.core.model.MessageRole.ASSISTANT,
                state = dev.kira.core.model.MessageState.COMPLETE,
                routeId = null,
                clientMessageId = dev.kira.core.model.ClientMessageId("cm$i"),
                errorCode = null,
                parts = listOf(dev.kira.core.model.MessagePart(0, dev.kira.core.model.PartKind.TEXT, "Message $i content", null)),
                createdAt = i.toLong(),
                updatedAt = i.toLong(),
            )
        }

        // COMPACT: targetTurns=8 (16 msgs), slackTurns=4 (8 msgs) -> append-only through 24 msgs.
        val h24 = mkHistory(24)
        val beforeRollover = ContextAssembler.assemble(
            spaceInstructions = null,
            profileBlock = "",
            rollingSummary = null,
            recentHistory = h24,
            retrievedMemories = emptyList(),
            maxContextTokens = 128_000,
            contextPreset = ChatContextPreset.COMPACT,
            anchorMessageId = null,
        )
        assertEquals(24, beforeRollover.historyMessages.size)
        assertNull(beforeRollover.newAnchorMessageId)
        assertTrue(beforeRollover.evictedMessages.isEmpty())
        assertTrue("browser_open" in beforeRollover.systemPrompt, "CORE_SYSTEM_PROMPT must mention live browser_open")

        // At 25 messages (> 24), rollover advances anchor cleanly to a USER message boundary keeping <= 16 msgs.
        val h25 = mkHistory(25)
        val rolled = ContextAssembler.assemble(
            spaceInstructions = null,
            profileBlock = "",
            rollingSummary = null,
            recentHistory = h25,
            retrievedMemories = emptyList(),
            maxContextTokens = 128_000,
            contextPreset = ChatContextPreset.COMPACT,
            anchorMessageId = null,
        )
        val anchor1 = assertNotNull(rolled.newAnchorMessageId)
        assertTrue(rolled.historyMessages.size <= 16)
        assertEquals(dev.kira.core.model.MessageRole.USER, rolled.historyMessages.first().role)
        assertEquals(anchor1, rolled.historyMessages.first().id.value)
        assertEquals(25, rolled.evictedMessages.size + rolled.historyMessages.size)
        assertTrue(rolled.evictedMessages.none { ev -> rolled.historyMessages.any { it.id == ev.id } })

        // Subsequent turns from anchor1 stay strictly append-only (identical anchor!) until hitting slack again.
        val h30 = mkHistory(30)
        val appended = ContextAssembler.assemble(
            spaceInstructions = null,
            profileBlock = "",
            rollingSummary = "Earlier summary",
            recentHistory = h30,
            retrievedMemories = emptyList(),
            maxContextTokens = 128_000,
            contextPreset = ChatContextPreset.COMPACT,
            anchorMessageId = anchor1,
        )
        assertEquals(anchor1, appended.newAnchorMessageId, "anchor must stay byte-stable during slack window")
        assertEquals(rolled.historyMessages.map { it.id }, appended.historyMessages.take(rolled.historyMessages.size).map { it.id })
        assertEquals(rolled.evictedMessages.map { it.id }, appended.evictedMessages.map { it.id })

        // FULL keeps all 30 messages within 128k context window without eviction.
        val fullCtx = ContextAssembler.assemble(
            spaceInstructions = null,
            profileBlock = "",
            rollingSummary = null,
            recentHistory = h30,
            retrievedMemories = emptyList(),
            maxContextTokens = 128_000,
            contextPreset = ChatContextPreset.FULL,
            anchorMessageId = null,
        )
        assertEquals(30, fullCtx.historyMessages.size)
        assertNull(fullCtx.newAnchorMessageId)
    }

    @Test fun extractionKeepsSystemPromptCacheStableAndCandidateGateRejectsChatter() = runTest {
        val dir = Files.createTempDirectory("kira-mem-cache-gate").toFile()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test").open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val service = MemoryService(store)

            // Tightened CandidateGate skips short chatter, transient pings, and questions while admitting durable statements.
            assertFalse(CandidateGate.shouldExtract(listOf("ok thanks!"), chatIncognito = false, memoryPaused = false))
            assertFalse(CandidateGate.shouldExtract(listOf("تمام شكرا"), chatIncognito = false, memoryPaused = false))
            assertFalse(CandidateGate.shouldExtract(listOf("what is the bitcoin price today?"), chatIncognito = false, memoryPaused = false))
            assertTrue(CandidateGate.shouldExtract(listOf("I live in Cairo and prefer Kotlin over Java."), chatIncognito = false, memoryPaused = false))
            assertTrue(CandidateGate.shouldExtract(listOf("اسمي عبد الرحمن وأعمل مهندس برمجيات"), chatIncognito = false, memoryPaused = false))

            val port = ScriptedExtractor(
                ArrayDeque(
                    listOf(
                        """{"candidates":[${candidate("espresso", "I prefer drinking espresso every morning")}]}""" to StopReason.END_TURN,
                        """{"candidates":[]}""" to StopReason.END_TURN,
                    ),
                ),
            )
            val extractor = AutomaticMemoryExtractor(port, MemoryExtractionProcessor(store, service), service)
            // Turn 1: no existing active memories yet
            assertIs<Outcome.Success<List<ExtractionOutcome>>>(
                extractor.extractAfterTurn(spaceId, fastRoute, listOf(UserTurnSample("m1", "I prefer drinking espresso every morning"))),
            )
            // Turn 2: now 1 existing active memory ("espresso") is present in DB!
            assertIs<Outcome.Success<List<ExtractionOutcome>>>(
                extractor.extractAfterTurn(spaceId, fastRoute, listOf(UserTurnSample("m2", "I work as a senior engineer in Cairo"))),
            )
            assertEquals(2, port.requests.size)
            // Forensic Audit P5: systemPrompt MUST remain byte-identical across turns (existing memories live in USER message!).
            assertEquals(port.requests[0].systemPrompt, port.requests[1].systemPrompt, "Extraction systemPrompt must stay byte-identical for prefix caching")
            assertFalse("espresso" in port.requests[1].systemPrompt.orEmpty(), "Existing memories must NOT pollute systemPrompt")
            val userPayload2 = port.requests[1].messages.single().parts.filterIsInstance<dev.kira.domain.providers.InferencePart.Text>().single().text
            assertTrue("espresso" in userPayload2, "Existing active memories must be passed in USER payload: $userPayload2")
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun embedQueriesBatchesMultipleQueriesIntoSingleProviderCall() = runTest {
        val dir = Files.createTempDirectory("kira-mem-batch-emb").toFile()
        val secrets = InMemorySecretStore()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test").open() as StoreOpenResult.Opened).store
        try {
            val embedRequests = mutableListOf<List<String>>()
            val fakePort = object : InferencePort {
                override val dialect = Dialect.OPENAI_RESPONSES
                override suspend fun listModels(account: ProviderAccount) = Outcome.Success(emptyList<dev.kira.domain.providers.RemoteModel>())
                override fun stream(request: InferenceRequest) = flow<InferenceEvent> { }
                override suspend fun embed(request: dev.kira.domain.providers.EmbedRequest): Outcome<dev.kira.domain.providers.EmbedResult> {
                    embedRequests += request.texts
                    val vecs = request.texts.mapIndexed { idx, _ -> floatArrayOf((idx + 1).toFloat(), 0f) }
                    return Outcome.Success(dev.kira.domain.providers.EmbedResult(vecs, request.route.modelId, TokenUsage(12, 0, 0, 0)))
                }
            }
            val accounts = dev.kira.domain.providers.AccountRepository(store, secrets)
            val routes = dev.kira.domain.providers.RouteRepository(store)
            val acc = (accounts.addAccount("OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com", "sk-test-emb") as Outcome.Success).value
            routes.addRoute(acc.id, "text-embedding-3-small", role = ModelRole.EMBEDDINGS)
            val selector = dev.kira.domain.providers.RouteSelector(accounts, routes, dev.kira.domain.providers.CatalogService(pinnedPublicKey = null))
            val embSvc = EmbeddingService(store, selector, dev.kira.domain.providers.DialectRegistry(listOf(fakePort)))
            val memEmb = MemoryEmbeddings(store, embSvc, MemoryService(store))
            val spaceId = SpaceId(store.spaces.list().first().id)

            val res = memEmb.queryBatch(listOf("name", "city", "name", "work"), spaceId)
            assertEquals("text-embedding-3-small", res?.first)
            assertEquals(1, embedRequests.size, "Multi-query retrieval must batch into 1 HTTP request")
            assertEquals(listOf("name", "city", "work"), embedRequests.single())
            val vectors = res!!.second
            assertEquals(4, vectors.size)
            assertEquals(1f, vectors[0]!![0])
            assertEquals(2f, vectors[1]!![0])
            assertEquals(1f, vectors[2]!![0])
            assertEquals(3f, vectors[3]!![0])
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun nearDuplicateArabicExtractedMemoryMergesIntoExistingInsteadOfDuplicating() = runTest {
        val dir = Files.createTempDirectory("kira-mem-dedup-test").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val service = MemoryService(store)
            val processor = MemoryExtractionProcessor(store, service)
            val spaceId = SpaceId(store.spaces.list().first().id)

            // Seed explicit 100% memory matching the live iPhone screenshot case
            val turn1 = "عبد الرحمن بيفضّل إن موافقته على أي طلب تشغّلني وأكمل المهمة فوراً بدون توقف ولا انتظار رسالة تانية."
            val seedOutcomes = processor.processCandidates(
                spaceId = spaceId,
                userTurns = listOf(UserTurnSample("m-seed-1", turn1)),
                candidates = listOf(
                    ExtractionCandidate(
                        op = "ADD",
                        type = "instruction",
                        subject = "user",
                        predicate = "approval_behavior_rule",
                        value = "موافقته على أي طلب تشغّلني وأكمل المهمة فوراً بدون توقف ولا انتظار رسالة تانية",
                        displayText = turn1,
                        quote = turn1,
                        confidence = 1.0,
                    ),
                ),
            )
            assertEquals(1, seedOutcomes.filterIsInstance<ExtractionOutcome.Applied>().size)

            // Now auto-extraction emits a slightly shorter 80% copy with a different predicate slug
            val turn2 = "موافقته على أي طلب تشغّلني وأكمل المهمة فوراً بدون توقف"
            val outcomes = processor.processCandidates(
                spaceId = spaceId,
                userTurns = listOf(UserTurnSample("m-dedup-1", turn2)),
                candidates = listOf(
                    ExtractionCandidate(
                        op = "ADD",
                        type = "instruction",
                        subject = "user",
                        predicate = "post_approval_continuation",
                        value = turn2,
                        displayText = "عبد الرحمن بيفضّل إن موافقته على أي طلب تشغّلني وأكمل المهمة فوراً بدون توقف.",
                        quote = turn2,
                        confidence = 0.80,
                    ),
                ),
            )
            val applied = outcomes.filterIsInstance<ExtractionOutcome.Applied>()
            assertEquals(1, applied.size, "Near-duplicate Arabic memory should merge/confirm rather than reject")
            assertEquals(ExtractionOp.CONFIRM, applied.single().op)
            val active = service.listActive(spaceId)
            assertEquals(1, active.size, "Near-duplicate Arabic memory must not create a second active card")
            assertEquals(1.0, store.memories.get(active.single().id)!!.confidence)

            // Also verify one-time cleanup merges pre-existing active near-duplicate rows non-destructively
            store.memories.create(
                spaceId = spaceId.value,
                scope = MemoryScopeKind.PERSONAL.wire,
                type = MemoryType.INSTRUCTION.wire,
                subject = "user",
                predicate = "legacy_dup_slug",
                valueText = turn2,
                displayText = "عبد الرحمن بيفضّل إن موافقته على أي طلب تشغّلني وأكمل المهمة فوراً بدون توقف.",
                language = "ar",
                confidence = 0.80,
                status = MemoryStatus.ACTIVE.wire,
                origin = MemoryOrigin.AUTO.wire,
            )
            assertEquals(2, service.listActive(spaceId).size)
            val retired = service.deduplicateExistingActiveNearDuplicates(spaceId)
            assertEquals(1, retired)
            assertEquals(1, service.listActive(spaceId).size)
            assertEquals(1.0, store.memories.get(service.listActive(spaceId).single().id)!!.confidence)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}
