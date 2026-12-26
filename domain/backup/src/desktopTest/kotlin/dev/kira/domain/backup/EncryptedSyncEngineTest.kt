package dev.kira.domain.backup

import dev.kira.core.common.KiraClock
import dev.kira.security.crypto.Ed25519
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.LifeItemSaveResult
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.KiraError
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.core.model.Outcome
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressLogEntry
import dev.kira.security.net.EgressLogSink
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.security.net.DestinationPolicy
import dev.kira.domain.tools.daemon.DaemonBridgePort
import dev.kira.domain.tools.daemon.DaemonEventRecord
import dev.kira.domain.tools.daemon.DaemonHostInfo
import dev.kira.domain.tools.daemon.DaemonOtaRequest
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EncryptedSyncEngineTest {
    private class TestClock(var now: Long) : KiraClock {
        override fun nowMillis(): Long = now
    }

    private class InMemorySyncTransport(
        override val hubKind: String = "webdav",
        override val endpointUrl: String = "https://sync.example.test/dav",
    ) : SyncTransport {
        val blobs = linkedMapOf<String, MutableMap<String, ByteArray>>() // deviceDir -> (fileName -> bytes)

        override suspend fun listPeerDeviceDirs(hubId: String): Outcome<List<String>> =
            Outcome.Success(blobs.keys.sorted())

        override suspend fun listBatches(
            hubId: String,
            deviceDir: String,
            afterFileName: String?,
        ): Outcome<List<RemoteBatchDescriptor>> {
            val files = blobs[deviceDir].orEmpty().keys.sorted()
                .filter { afterFileName == null || it > afterFileName }
                .map { RemoteBatchDescriptor(deviceDir, it) }
            return Outcome.Success(files)
        }

        override suspend fun uploadBatch(
            hubId: String,
            deviceDir: String,
            fileName: String,
            envelopeBytes: ByteArray,
        ): Outcome<Unit> {
            blobs.getOrPut(deviceDir) { linkedMapOf() }[fileName] = envelopeBytes.copyOf()
            return Outcome.Success(Unit)
        }

        override suspend fun downloadBatch(
            hubId: String,
            deviceDir: String,
            fileName: String,
        ): Outcome<ByteArray> {
            val b = blobs[deviceDir]?.get(fileName)
                ?: return Outcome.Failure(KiraError.Storage("missing batch $deviceDir/$fileName"))
            return Outcome.Success(b.copyOf())
        }
    }

    @Test fun twoStoreRoundtripCoalescesEditsEnforcesNeverSyncedAndTombstoneWinsForever() = runTest {
        val dirA = Files.createTempDirectory("kira-sync-a").toFile()
        val dirB = Files.createTempDirectory("kira-sync-b").toFile()
        val clockA = TestClock(1_760_000_000_000L)
        val clockB = TestClock(1_760_000_005_000L)
        val storeA = (KiraStoreOpener(JvmEncryptedDriverFactory(dirA), StoreKeyProvider(InMemorySecretStore()), "0.1.0", clock = clockA::nowMillis)
            .open() as StoreOpenResult.Opened).store
        val storeB = (KiraStoreOpener(JvmEncryptedDriverFactory(dirB), StoreKeyProvider(InMemorySecretStore()), "0.1.0", clock = clockB::nowMillis)
            .open() as StoreOpenResult.Opened).store

        try {
            val rootKey = ByteArray(32) { (it * 13 + 7).toByte() }
            val kpA = Ed25519.keyPairFromSeed(ByteArray(32) { (it + 1).toByte() })
            val kpB = Ed25519.keyPairFromSeed(ByteArray(32) { (it + 65).toByte() })
            val hubId = "hub-primary"
            val transport = InMemorySyncTransport()

            val engineA = EncryptedSyncEngine(
                store = storeA,
                hubId = hubId,
                deviceId = "devA",
                keys = SyncKeyMaterial(rootKey, kpA, mapOf("devB" to kpB.publicKey)),
                transport = transport,
                clock = clockA,
            )
            val engineB = EncryptedSyncEngine(
                store = storeB,
                hubId = hubId,
                deviceId = "devB",
                keys = SyncKeyMaterial(rootKey, kpB, mapOf("devA" to kpA.publicKey)),
                transport = transport,
                clock = clockB,
            )

            // Populate Device A with syncable + NEVER-SYNCED items + rapid repeated edits.
            val spaceA = storeA.spaces.create("Work Sync")
            val chat = storeA.chats.create(spaceA.id, "Architecture")
            val userMsg = storeA.messages.insertUserMessage(chat.id, "cm-u1", "Hello from A").message
            storeA.messages.transition(userMsg.id, "sending", "complete")
            val reply = storeA.messages.startAssistant(chat.id, userMsg.id, "r1", "cm-a1")
            repeat(6) { i -> storeA.messages.checkpoint(reply.id, 0, "text", "Draft $i") }
            storeA.messages.checkpoint(reply.id, 0, "text", "Final synced reply from A")
            storeA.messages.transition(reply.id, "streaming", "complete")

            val note = storeA.notes.createNote(spaceA.id, "Release checklist", "v0")
            repeat(8) { i -> storeA.notes.updateNote(note.id, "Release checklist", "v${i + 1}") }
            storeA.notes.addChecklistItem(spaceA.id, note.id, "Run tests", position = 0L)

            val memory = storeA.memories.create(spaceA.id, "space", "fact", "user", "editor", "Neovim", displayText = "Uses Neovim")
            val reminder = storeA.notifications.createReminder(spaceA.id, "Ship v2", "Check CI", 1_800_000_000_000L, "UTC", "2027-01-15T08:00:00")
            val life = (storeA.lifeHub.saveItem(spaceA.id, "action", "Renew passport", category = "Admin", entityName = "Self") as LifeItemSaveResult.Saved).entry.item
            val skill = storeA.skills.create(spaceA.id, "triage", "Triage", "Bug triage", sha256 = "deadbeef", bodyMd = "# Triage")

            // NEVER-SYNCED items on Device A:
            val incogChat = storeA.chats.create(spaceA.id, "Private Incognito", incognito = true)
            val incogMsg = storeA.messages.insertUserMessage(incogChat.id, "cm-incog", "TOP SECRET INCOGNITO").message
            storeA.messages.transition(incogMsg.id, "sending", "complete")
            storeA.effects.addStandingRule(spaceA.id, "shell_exec", "*", null)
            val effect = storeA.effects.propose(spaceA.id, null, "webhook", "https://example.com", "{}", "hash1")
            storeA.effects.recordDecision(effect.id, approved = true)
            storeA.settings.put("app_lock.enabled", "true")
            storeA.settings.put("biometric.key_id", "local-bio-1")
            storeA.settings.put("local.device_secret", "never-sync-me")
            storeA.settings.put("provider.api_key", "local-api-credential-placeholder")
            storeA.settings.put("ui.language", "ar") // portable setting SHOULD sync

            // Consequential connections: active + unquarantined + secret_ref on A -> MUST arrive quarantined & disabled on B!
            storeA.mcp.addServer("mcp-1", "GitHub MCP", "http", "https://mcp.example.com", authKind = "header", secretRef = "mcp/secret-1", enabled = true, quarantined = false)
            storeA.t3.addMachine("t3-1", "Home Rig", "https://t3.example.com", "env-1", "client-1", modeLimit = "full_access", secretRef = "t3/live-token", status = "connected", quarantined = false)

            // Push from Device A
            val pushA = assertIs<Outcome.Success<SyncPushReport>>(engineA.pushPending()).value
            assertNotNull(pushA.pushedBatchId)
            assertTrue(pushA.coalescedEvents > pushA.recordsPushed, "repeated edits & checkpoints must coalesce")

            // Verify blind ciphertext on transport contains ZERO plaintext secrets or note/message text.
            val allCipherBytes = transport.blobs.values.flatMap { it.values }.map { it.decodeToString() }.joinToString("\n")
            assertFalse(allCipherBytes.contains("Final synced reply from A"))
            assertFalse(allCipherBytes.contains("TOP SECRET INCOGNITO"))
            assertFalse(allCipherBytes.contains("local-api-credential-placeholder"))
            assertFalse(allCipherBytes.contains("mcp/secret-1"))
            assertFalse(allCipherBytes.contains("t3/live-token"))

            // Pull on Device B
            val pullB = assertIs<Outcome.Success<SyncPullReport>>(engineB.pullRemote()).value
            assertEquals(1, pullB.batchesProcessed)
            assertTrue(pullB.upsertsApplied >= 10)

            // Verify synced data on Device B
            assertEquals("Work Sync", storeB.spaces.get(spaceA.id)?.name)
            assertEquals("Architecture", storeB.chats.get(chat.id)?.title)
            val syncedMessages = storeB.messages.list(chat.id)
            assertEquals(2, syncedMessages.size)
            assertEquals("Final synced reply from A", storeB.messages.parts(reply.id).single().body)
            assertEquals("v8", storeB.notes.getNote(note.id)?.body)
            assertEquals(1, storeB.notes.listChecklist(note.id).size)
            assertEquals("Uses Neovim", storeB.memories.get(memory.id)?.display_text)
            assertEquals("Ship v2", storeB.notifications.getReminder(reminder.id)?.title)
            assertEquals("Renew passport", storeB.lifeHub.getItem(life.id)?.item?.title)
            assertEquals("# Triage", storeB.skills.get(skill.id)?.body_md)
            assertEquals("ar", storeB.settings.get("ui.language"))

            // Verify NEVER-SYNCED items NEVER leaked to Device B!
            assertNull(storeB.chats.get(incogChat.id), "incognito chat must never sync")
            assertNull(storeB.messages.get(incogMsg.id), "incognito message must never sync")
            assertEquals(emptyList(), storeB.effects.standingRules(spaceA.id, "shell_exec", clockB.nowMillis()), "standing_rule must never sync")
            assertEquals(emptyList(), storeB.effects.approvals(effect.id), "approval must never sync")
            assertNull(storeB.settings.get("app_lock.enabled"), "device-bound setting must never sync")
            assertNull(storeB.settings.get("biometric.key_id"), "biometric setting must never sync")
            assertNull(storeB.settings.get("local.device_secret"), "local setting must never sync")
            assertNull(storeB.settings.get("provider.api_key"), "secret-like setting must never sync")

            // Verify MCP & T3 arrived quarantined and disabled with zero live secrets!
            val mcpOnB = assertNotNull(storeB.mcp.getServer("mcp-1"))
            assertEquals(1L, mcpOnB.quarantined)
            assertEquals(0L, mcpOnB.enabled)
            assertNull(mcpOnB.secret_ref)
            val t3OnB = assertNotNull(storeB.t3.getMachine("t3-1"))
            assertEquals(1L, t3OnB.quarantined)
            assertEquals("signed_out", t3OnB.status)
            assertFalse(t3OnB.secret_ref == "t3/live-token")

            // Verify Tombstone-Wins Forever:
            // Device B permanently deletes the note, chat, memory, reminder, life item, and skill.
            clockB.now += 10_000L
            assertTrue(storeB.notes.hardDeleteNote(note.id))
            storeB.chats.trash(chat.id)
            assertTrue(storeB.chats.deleteTrashedNow(chat.id))
            assertTrue(storeB.memories.forget(memory.id))
            assertTrue(storeB.notifications.hardDeleteReminder(spaceA.id, reminder.id))
            assertTrue(storeB.lifeHub.hardDeleteItem(spaceA.id, life.id))
            assertTrue(storeB.skills.deletePermanently(skill.id))

            val pushB = assertIs<Outcome.Success<SyncPushReport>>(engineB.pushPending()).value
            assertNotNull(pushB.pushedBatchId)

            // Device A pulls B's tombstones -> all 6 entities vanish on Device A and enter deletion_log.
            val pullA = assertIs<Outcome.Success<SyncPullReport>>(engineA.pullRemote()).value
            assertEquals(6, pullA.tombstonesApplied)
            assertNull(storeA.notes.getNoteIncludingTrashed(note.id))
            assertNull(storeA.chats.get(chat.id))
            assertNull(storeA.memories.get(memory.id))
            assertNull(storeA.notifications.getReminderIncludingTrashed(reminder.id))
            assertNull(storeA.lifeHub.getItem(life.id))
            assertNull(storeA.skills.get(skill.id))

            // Even if a future/skewed stale upsert with a HIGHER HLC tries to resurrect the deleted note, Tombstone-Wins Forever rejects it!
            val kBatch = SyncCrypto.deriveBatchKey(rootKey, hubId)
            val kBlobName = SyncCrypto.deriveBlobNameKey(rootKey, hubId)
            val futureHlc = Hlc(clockB.now + 9_999_999L, 0, "devB").toWireString()
            val zombieBatch = SyncBatch(
                hubId = hubId,
                deviceId = "devB",
                batchId = "01ZOMBIE000000000000000000",
                hlc = futureHlc,
                maxLocalSeq = 999L,
                records = listOf(
                    SyncRecord.Upsert(
                        entityKind = "note",
                        entityId = note.id,
                        hlc = futureHlc,
                        note = BackupNote(note.id, spaceA.id, "Resurrected?", "Must never revive!"),
                    ),
                ),
            )
            val zombieEnvelope = engineB.sealAndSignBatch(zombieBatch, kBatch)
            val dirForB = SyncCrypto.blindDeviceDir(kBlobName, "devB")
            transport.uploadBatch(hubId, dirForB, SyncCrypto.batchFileName(futureHlc, zombieBatch.batchId), zombieEnvelope)

            val pullZombie = assertIs<Outcome.Success<SyncPullReport>>(engineA.pullRemote()).value
            assertEquals(1, pullZombie.batchesProcessed)
            assertEquals(0, pullZombie.upsertsApplied)
            assertEquals(1, pullZombie.staleOrBlockedIgnored)
            assertNull(storeA.notes.getNoteIncludingTrashed(note.id), "tombstoned note must never be resurrected by stale upsert")
        } finally {
            storeA.close()
            storeB.close()
            dirA.deleteRecursively()
            dirB.deleteRecursively()
        }
    }

    @Test fun rejectsTamperedCiphertextAndUntrustedSigner() = runTest {
        val dir = Files.createTempDirectory("kira-sync-tamper").toFile()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0").open() as StoreOpenResult.Opened).store
        try {
            val rootKey = ByteArray(32) { 42 }
            val kpA = Ed25519.keyPairFromSeed(ByteArray(32) { 1 })
            val kpRogue = Ed25519.keyPairFromSeed(ByteArray(32) { 99 })
            val transport = InMemorySyncTransport()
            val engineA = EncryptedSyncEngine(store, "hub-1", "devA", SyncKeyMaterial(rootKey, kpA), transport)
            val engineRogue = EncryptedSyncEngine(store, "hub-1", "devRogue", SyncKeyMaterial(rootKey, kpRogue), transport)
            val kBatch = SyncCrypto.deriveBatchKey(rootKey, "hub-1")

            val batch = SyncBatch("kira-sync-batch-v1", "hub-1", "devRogue", "b1", Hlc(1000L, 0, "devRogue").toWireString(), 1L, emptyList())
            val rogueEnv = engineRogue.sealAndSignBatch(batch, kBatch)
            val untrusted = engineA.verifyAndDecryptBatch(rogueEnv, kBatch)
            assertIs<Outcome.Failure>(untrusted)
            assertIs<KiraError.Auth>(untrusted.error)

            // Trusted peer, but tampered envelope byte -> rejected
            val engineVerifier = EncryptedSyncEngine(
                store,
                "hub-1",
                "devA",
                SyncKeyMaterial(rootKey, kpA, mapOf("devRogue" to kpRogue.publicKey)),
                transport,
            )
            val tampered = rogueEnv.decodeToString().replace("b1", "b2").encodeToByteArray()
            val tamperedRes = engineVerifier.verifyAndDecryptBatch(tampered, kBatch)
            assertIs<Outcome.Failure>(tamperedRes)
            assertIs<KiraError.Auth>(tamperedRes.error)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun webDavAndDaemonTransportsRouteThroughEgressBrokerAndDaemonBridgePort() = runTest {
        val webdavStorage = linkedMapOf<String, ByteArray>()
        val logged = mutableListOf<EgressLogEntry>()
        val origin = Origin("https", "dav.example.test", 443)
        val mockEngine = MockEngine { request ->
            val path = request.url.encodedPath
            when (request.method) {
                HttpMethod("MKCOL") -> respond("", HttpStatusCode.Created)
                HttpMethod.Put -> {
                    val bytes = (request.body as OutgoingContent.ByteArrayContent).bytes()
                    webdavStorage[path] = bytes
                    respond("", HttpStatusCode.Created)
                }
                HttpMethod.Get -> {
                    val bytes = webdavStorage[path]
                    if (bytes != null) respond(bytes, HttpStatusCode.OK) else respond("", HttpStatusCode.NotFound)
                }
                HttpMethod("PROPFIND") -> {
                    val hrefs = if (path.endsWith("/devices/")) {
                        webdavStorage.keys
                            .map { it.substringAfter("/devices/").substringBefore("/") }
                            .distinct()
                            .joinToString("") { "<D:response><D:href>/dav/devices/$it/</D:href></D:response>" }
                    } else {
                        webdavStorage.keys
                            .filter { it.startsWith(path) }
                            .joinToString("") { "<D:response><D:href>$it</D:href></D:response>" }
                    }
                    respond(
                        "<D:multistatus xmlns:D=\"DAV:\">$hrefs</D:multistatus>",
                        HttpStatusCode.MultiStatus,
                        headersOf(HttpHeaders.ContentType, ContentType.Application.Xml.toString()),
                    )
                }
                else -> respond("", HttpStatusCode.MethodNotAllowed)
            }
        }
        val broker = EgressBroker(
            policy = DestinationPolicy(listOf(AllowedDestination(origin, setOf(EgressPurpose.SYNC), label = "WebDAV"))),
            log = EgressLogSink { logged += it },
            engines = { mockEngine },
        )
        try {
            val dav = WebDavSyncTransport(broker, "https://dav.example.test/dav")
            val payload = "opaque-ksync-envelope".encodeToByteArray()
            assertIs<Outcome.Success<Unit>>(dav.uploadBatch("hub-1", "deadbeef01", "batch-0001-ulid1.ksync", payload))
            val peers = assertIs<Outcome.Success<List<String>>>(dav.listPeerDeviceDirs("hub-1")).value
            assertEquals(listOf("deadbeef01"), peers)
            val batches = assertIs<Outcome.Success<List<RemoteBatchDescriptor>>>(dav.listBatches("hub-1", "deadbeef01")).value
            assertEquals(listOf("batch-0001-ulid1.ksync"), batches.map { it.fileName })
            val fetched = assertIs<Outcome.Success<ByteArray>>(dav.downloadBatch("hub-1", "deadbeef01", "batch-0001-ulid1.ksync")).value
            assertEquals("opaque-ksync-envelope", fetched.decodeToString())
            assertTrue(logged.all { it.purpose == EgressPurpose.SYNC })
        } finally {
            broker.close()
        }

        // DaemonSyncTransport over DaemonBridgePort.callRpc("sync.*", ...)
        val rpcStore = linkedMapOf<String, MutableMap<String, String>>()
        val fakeDaemon = object : DaemonBridgePort {
            override val supported: Boolean = true
            override suspend fun health(daemonId: String): Outcome<DaemonHostInfo> = throw UnsupportedOperationException()
            override suspend fun pollEvents(daemonId: String, afterSeq: Long, limit: Int): Outcome<List<DaemonEventRecord>> = throw UnsupportedOperationException()
            override suspend fun requestOtaUpdate(daemonId: String, request: DaemonOtaRequest): Outcome<String> = throw UnsupportedOperationException()
            override suspend fun callRpc(daemonId: String, method: String, params: JsonObject): Outcome<JsonObject> {
                return when (method) {
                    "sync.push_batch" -> {
                        val dev = params["device_dir"]!!.jsonPrimitive.content
                        val file = params["file_name"]!!.jsonPrimitive.content
                        val b64 = params["envelope_b64"]!!.jsonPrimitive.content
                        rpcStore.getOrPut(dev) { linkedMapOf() }[file] = b64
                        Outcome.Success(buildJsonObject { put("ok", true) })
                    }
                    "sync.list_peers" -> Outcome.Success(
                        buildJsonObject { put("devices", buildJsonArray { rpcStore.keys.forEach { add(JsonPrimitive(it)) } }) },
                    )
                    "sync.list_batches" -> {
                        val dev = params["device_dir"]!!.jsonPrimitive.content
                        val after = params["after_file"]?.jsonPrimitive?.contentOrNull
                        val files = rpcStore[dev].orEmpty().keys.sorted().filter { after == null || it > after }
                        Outcome.Success(
                            buildJsonObject { put("batches", buildJsonArray { files.forEach { add(JsonPrimitive(it)) } }) },
                        )
                    }
                    "sync.pull_batch" -> {
                        val dev = params["device_dir"]!!.jsonPrimitive.content
                        val file = params["file_name"]!!.jsonPrimitive.content
                        Outcome.Success(buildJsonObject { put("envelope_b64", rpcStore[dev]!![file]!!) })
                    }
                    else -> Outcome.Failure(KiraError.InvalidRequest("unknown rpc $method"))
                }
            }
        }
        val daemonTransport = DaemonSyncTransport(fakeDaemon, "daemon-home")
        assertIs<Outcome.Success<Unit>>(daemonTransport.uploadBatch("hub-1", "peer99", "batch-0002-ulid2.ksync", "cipher".encodeToByteArray()))
        assertEquals(listOf("peer99"), assertIs<Outcome.Success<List<String>>>(daemonTransport.listPeerDeviceDirs("hub-1")).value)
        assertEquals(listOf("batch-0002-ulid2.ksync"), assertIs<Outcome.Success<List<RemoteBatchDescriptor>>>(daemonTransport.listBatches("hub-1", "peer99")).value.map { it.fileName })
        assertEquals("cipher", assertIs<Outcome.Success<ByteArray>>(daemonTransport.downloadBatch("hub-1", "peer99", "batch-0002-ulid2.ksync")).value.decodeToString())
    }
}
