package dev.kira.buildlogic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ModuleRulesTest {
    private fun ok(from: String, to: String, config: String = "commonMainImplementation") =
        assertNull(ModuleRules.checkProject(from, to, config), "$from -> $to should be allowed")

    private fun bad(from: String, to: String, config: String = "commonMainImplementation") =
        assertNotNull(ModuleRules.checkProject(from, to, config), "$from -> $to should be rejected")

    @Test fun uiMayUseDomainDesignSystemAndValueTypes() {
        ok(":ui:feature-chat", ":domain:conversations")
        ok(":ui:feature-chat", ":ui:designsystem")
        ok(":ui:feature-chat", ":core:model")
    }

    @Test fun uiMayNotReachStorageNetworkAdaptersOrOtherFeatures() {
        bad(":ui:feature-chat", ":core:database")
        bad(":ui:feature-chat", ":core:net")
        bad(":ui:feature-chat", ":providers:openai")
        bad(":ui:feature-chat", ":integrations:t3code")
        bad(":ui:feature-chat", ":ui:feature-memory")
        bad(":ui:designsystem", ":ui:feature-chat")
    }

    @Test fun domainDependsOnlyOnCoreAndDomain() {
        ok(":domain:orchestrator", ":core:model")
        ok(":domain:orchestrator", ":domain:providers")
        bad(":domain:orchestrator", ":providers:anthropic")
        bad(":domain:orchestrator", ":platform:audio")
        bad(":domain:orchestrator", ":ui:designsystem")
    }

    @Test fun coreIsTheBottomLayer() {
        ok(":core:database", ":core:crypto")
        bad(":core:database", ":domain:memory")
    }

    @Test fun adaptersImplementDomainInterfaces() {
        ok(":providers:openai", ":core:net")
        ok(":providers:openai", ":domain:providers")
        ok(":integrations:t3code", ":domain:t3")
        ok(":platform:audio", ":domain:voice")
        bad(":providers:openai", ":integrations:mcp-client")
        bad(":platform:audio", ":ui:feature-voice")
    }

    @Test fun appIsTheCompositionRoot() {
        ok(":app:shared", ":providers:openai")
        ok(":app:shared", ":core:database")
        ok(":app:android", ":app:shared", "implementation")
    }

    @Test fun testOnlyModulesStayInTests() {
        ok(":domain:memory", ":core:testing", "commonTestImplementation")
        ok(":ui:feature-chat", ":testing:fixtures", "desktopTestImplementation")
        bad(":domain:memory", ":core:testing")
        bad(":app:shared", ":testing:fixtures")
        ok(":testing:eval", ":testing:fixtures", "implementation")
        bad(":testing:eval", ":app:shared", "implementation")
    }

    @Test fun onlyCoreNetMayUseKtorEngines() {
        assertNull(ModuleRules.checkExternal(":core:net", "io.ktor", "ktor-client-okhttp", "androidMainImplementation"))
        assertNotNull(ModuleRules.checkExternal(":providers:openai", "io.ktor", "ktor-client-okhttp", "jvmMainImplementation"))
        assertNotNull(ModuleRules.checkExternal(":app:shared", "io.ktor", "ktor-client-darwin-jvm", "iosMainImplementation"))
        assertNull(ModuleRules.checkExternal(":providers:openai", "io.ktor", "ktor-client-core", "commonMainImplementation"))
        assertNull(ModuleRules.checkExternal(":providers:openai", "io.ktor", "ktor-client-mock", "commonTestImplementation"))
    }

    @Test fun onlyTheDesignSystemDependsOnNativeCmpKit() {
        val group = ModuleRules.NATIVE_CMP_KIT_GROUP
        assertNull(ModuleRules.checkExternal(":ui:designsystem", group, "kira-ui", "commonMainImplementation"))
        assertNotNull(ModuleRules.checkExternal(":ui:chat", group, "kira-ui", "commonMainImplementation"))
        assertNotNull(ModuleRules.checkExternal(":app:shared", group, "kira-file-picker", "commonMainImplementation"))
    }
}

class EgressRuleTest {
    @Test fun findsConstructorsAndDslBuilders() {
        val src = """
            package x
            val a = HttpClient(OkHttp)
            val b = HttpClient {
                expectSuccess = true
            }
            val c = io.ktor.client.HttpClient()
        """.trimIndent()
        assertEquals(listOf(2, 3, 6), EgressRule.findConstructions(src))
    }

    @Test fun ignoresTypesCommentsStringsAndSimilarNames() {
        val src = """
            fun client(): HttpClient {
                return broker.client()
            }
            val x: HttpClient = broker.client()
            // HttpClient(OkHttp) in a comment
            /* HttpClient { } */
            val s = "HttpClient()"
            val cfg = HttpClientConfig<Nothing>()
            class Wrapper(private val client: HttpClient)
        """.trimIndent()
        assertEquals(emptyList(), EgressRule.findConstructions(src))
    }
}

class CryptoRngRuleTest {
    @Test fun flagsRandomDefaultAndStaticNextCalls() {
        val src = """
            val a = Random.Default
            val b = Random.nextBytes(16)
            val c = kotlin.random.Random.nextInt(10)
        """.trimIndent()
        assertEquals(listOf(1, 2, 3), CryptoRngRule.findViolations(src))
    }

    @Test fun allowsSecureRandomSourceAndInjectedRandomParameter() {
        val src = """
            val a = SecureRandomSource.random.nextBytes(24)
            fun make(random: Random = SecureRandomSource.random) = random.nextInt(64)
            // Random.Default in comment
            val s = "Random.nextBytes(16)"
        """.trimIndent()
        assertEquals(emptyList(), CryptoRngRule.findViolations(src))
    }
}

class DomainBoundaryRuleTest {
    private val memorySource = """
        package dev.kira.domain.memory

        interface MemoryToolWriter {
            suspend fun saveFromTool()
        }

        enum class MemoryType { FACT }

        data class MemoryItem(val id: String)

        object ContextAssembler

        class MemoryService : MemoryToolWriter {
            override suspend fun saveFromTool() {}
        }

        internal class InternalMemoryHelper
    """.trimIndent()

    private val toolsSource = """
        package dev.kira.domain.tools.effects

        interface EffectGateway

        sealed interface Proposal

        class EffectBroker : EffectGateway
    """.trimIndent()

    private val siblingTypes = DomainBoundaryRule.findConcreteClasses(memorySource) +
        DomainBoundaryRule.findConcreteClasses(toolsSource)

    @Test fun classifiesOnlyPublicConcreteClassesAsRestricted() {
        assertEquals(
            setOf(
                DomainBoundaryRule.ConcreteType("dev.kira.domain.memory", "MemoryService"),
                DomainBoundaryRule.ConcreteType("dev.kira.domain.tools.effects", "EffectBroker"),
            ),
            siblingTypes,
        )
    }

    @Test fun acceptsCrossDomainSpiContractsAndValueTypes() {
        val consumer = """
            package dev.kira.domain.orchestrator

            import dev.kira.domain.memory.ContextAssembler
            import dev.kira.domain.memory.MemoryItem
            import dev.kira.domain.memory.MemoryToolWriter
            import dev.kira.domain.memory.MemoryType
            import dev.kira.domain.tools.effects.EffectGateway
            import dev.kira.domain.tools.effects.Proposal

            // Mentions MemoryService and EffectBroker only in comments and strings.
            class MemorySaveTool(private val writer: MemoryToolWriter) {
                val note = "EffectBroker"
            }

            class Orchestrator(private val gateway: EffectGateway)
        """.trimIndent()
        assertEquals(emptyList(), DomainBoundaryRule.findViolations(consumer, siblingTypes))
    }

    @Test fun rejectsCrossDomainConcreteServiceImportAndQualifiedReference() {
        val imported = """
            package dev.kira.domain.orchestrator

            import dev.kira.domain.memory.MemoryService
            import dev.kira.domain.tools.effects.EffectBroker as Broker

            class MemorySaveTool(private val service: MemoryService)
            class Orchestrator(private val broker: Broker)
        """.trimIndent()
        assertEquals(
            listOf(
                DomainBoundaryRule.Violation(3, "dev.kira.domain.memory.MemoryService"),
                DomainBoundaryRule.Violation(4, "dev.kira.domain.tools.effects.EffectBroker"),
            ),
            DomainBoundaryRule.findViolations(imported, siblingTypes),
        )

        val qualified = """
            package dev.kira.domain.orchestrator

            class MemorySaveTool(private val service: dev.kira.domain.memory.MemoryService)
        """.trimIndent()
        assertEquals(
            listOf(DomainBoundaryRule.Violation(3, "dev.kira.domain.memory.MemoryService")),
            DomainBoundaryRule.findViolations(qualified, siblingTypes),
        )

        val starImported = """
            package dev.kira.domain.orchestrator

            import dev.kira.domain.memory.*

            class MemorySaveTool(private val service: MemoryService)
        """.trimIndent()
        assertEquals(
            listOf(DomainBoundaryRule.Violation(5, "dev.kira.domain.memory.MemoryService")),
            DomainBoundaryRule.findViolations(starImported, siblingTypes),
        )
    }
}
