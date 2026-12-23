package dev.kira.platform.browser

import dev.kira.domain.orchestrator.BrowserAction
import dev.kira.domain.orchestrator.BrowserPageSnapshot
import dev.kira.domain.orchestrator.BrowserRefElement
import dev.kira.domain.orchestrator.BrowserUrlCheck
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BrowserGuardAndScriptsTest {

    @Test
    fun urlGuardAllowsPublicHttpsUrls() {
        val ok = BrowserUrlGuard.validate("https://example.com/shop/item?id=42")
        val allowed = assertIs<BrowserUrlCheck.Allowed>(ok)
        assertEquals("example.com", allowed.origin.host)
        assertEquals("https", allowed.origin.scheme)

        assertIs<BrowserUrlCheck.Allowed>(BrowserUrlGuard.validate("https://1.1.1.1/dns-query"))
    }

    @Test
    fun urlGuardBlocksUnsafeSchemesAndPrivateOrMetadataHosts() {
        val blockedUrls = listOf(
            "http://example.com",
            "file:///etc/passwd",
            "javascript:alert(1)",
            "data:text/html,<script>alert(1)</script>",
            "chrome://settings",
            "https://127.0.0.1/admin",
            "https://localhost:8443/api",
            "https://sub.localhost/api",
            "https://169.254.169.254/latest/meta-data/",
            "https://192.168.1.1/router",
            "https://10.0.0.5/internal",
            "https://172.16.0.1/panel",
            "https://100.64.0.1/cgnat",
            "https://[::1]/loopback",
            "https://[fe80::1]/link-local",
            "https://[fc00::1]/ula",
            "https://printer.local/status",
            "https://metadata.google.internal/",
            "https://intranet/home",
            "https://user:pass@example.com/",
            "https://127.0.0.1\\@example.com/",
        )
        for (url in blockedUrls) {
            assertIs<BrowserUrlCheck.Blocked>(
                BrowserUrlGuard.validate(url),
                "Expected URL to be blocked: $url",
            )
        }
    }

    @Test
    fun actionClassifierDetectsEnAndArIrreversibleLabelsWithoutFalsePositives() {
        val irreversible = listOf(
            "Post",
            "Post Reply",
            "Publish Article",
            "Tweet",
            "Send Message",
            "Buy Now",
            "Pay $19.99",
            "Place Order",
            "Checkout",
            "Purchase",
            "Confirm",
            "Delete Account",
            "Remove Item",
            "Authorize App",
            "Subscribe",
            "Transfer Funds",
            "Book Flight",
            "Submit",
            "نشر",
            "تغريد",
            "إرسال",
            "ارسال الرسالة",
            "شراء الآن",
            "دفع",
            "تأكيد الطلب",
            "حذف الحساب",
            "موافقة",
            "إتمام الشراء",
            "طلب الآن",
        )
        for (label in irreversible) {
            assertTrue(
                BrowserActionClassifier.isIrreversibleLabel(label),
                "Expected irreversible match for: $label",
            )
        }

        val safe = listOf("Bookmark", "Next page", "Search products", "Display settings", "About us", "التالي")
        for (label in safe) {
            assertFalse(
                BrowserActionClassifier.isIrreversibleLabel(label),
                "Expected safe non-irreversible label: $label",
            )
        }
    }

    @Test
    fun snapshotParserRedactsSensitiveFieldsAndEnrichesIrreversibleHints() {
        val raw = """
            {
              "snapshotId": "snap-1",
              "url": "https://shop.example.com/checkout",
              "title": "Checkout",
              "domain": "shop.example.com",
              "elements": [
                {"ref":"e1","role":"textbox","tag":"input","label":"Password","inputType":"password","valuePreview":"supersecret","sensitive":false,"irreversibleHint":false},
                {"ref":"e2","role":"textbox","tag":"input","label":"Card Number","inputType":"cc-number","valuePreview":"4111","sensitive":false,"irreversibleHint":false},
                {"ref":"e3","role":"button","tag":"button","label":"إتمام الشراء","sensitive":false,"irreversibleHint":false}
              ],
              "visibleTextExcerpt": "Review your cart",
              "truncated": false,
              "hasPasswordField": false,
              "hasPaymentField": false,
              "scrollPercent": 15
            }
        """.trimIndent()

        val parsed = BrowserJsScripts.parseSnapshotJson(raw)
        assertNotNull(parsed)
        assertTrue(parsed.hasPasswordField)
        assertTrue(parsed.hasPaymentField)
        assertEquals("[REDACTED]", parsed.elements[0].valuePreview)
        assertTrue(parsed.elements[0].sensitive)
        assertEquals("[REDACTED]", parsed.elements[1].valuePreview)
        assertTrue(parsed.elements[1].sensitive)
        assertTrue(parsed.elements[2].irreversibleHint)
    }

    @Test
    fun jsScriptsIncludeSafetyRedactionModalPriorityAndGenerousBudget() {
        val snapJs = BrowserJsScripts.snapshotScript(
            "snap-9",
            dev.kira.domain.orchestrator.BrowserSnapshotOptions(
                maxElements = 80,
                offset = 10,
                query = "tweet",
                selector = "[role=\"dialog\"]",
            ),
        )
        assertTrue(snapJs.contains("[REDACTED]"))
        assertTrue(snapJs.contains("data-kira-ref"))
        assertTrue(snapJs.contains(BrowserJsScripts.MAX_SNAPSHOT_CHARS.toString()))
        assertTrue(snapJs.contains("findActiveModal"))
        assertTrue(snapJs.contains("isOccludedByModal"))
        assertTrue(snapJs.contains("hasHardHiddenAncestor"))
        assertTrue(snapJs.contains("hasAriaHiddenAncestor"))
        assertTrue(snapJs.contains("collectRoots"))
        assertTrue(snapJs.contains("collectShadowTexts"))
        assertTrue(snapJs.contains("shadowRoot"))
        assertTrue(snapJs.contains("contentDocument"))
        assertTrue(snapJs.contains("display === \"contents\""))
        assertTrue(snapJs.contains("selectorMatched"))
        assertTrue(snapJs.contains("data-testid"))
        assertTrue(snapJs.contains("OFFSET = 10"))
        assertTrue(snapJs.contains("tweet"))
        assertTrue(snapJs.contains("إتمام"))
        assertTrue(snapJs.contains("place\\s+order"))

        val typeJs = BrowserJsScripts.actionScript(BrowserAction.Type("snap-9", "@e1", "hello \"world\"", submit = false))
        assertTrue(typeJs.contains("resolveKiraRef"))
        assertTrue(typeJs.contains("sensitive_field_blocked"))
        assertTrue(typeJs.contains("execCommand(\"insertText\""))
        assertTrue(typeJs.contains("missingSuffix"))
        assertTrue(typeJs.contains("ClipboardEvent"))
        assertTrue(typeJs.contains("hello \\\"world\\\""))

        val keyJs = BrowserJsScripts.actionScript(BrowserAction.PressKey("snap-9", "Control+Enter", "@e1"))
        assertTrue(keyJs.contains("Control+Enter"))
        assertTrue(keyJs.contains("ctrlKey"))

        val focusJs = BrowserJsScripts.actionScript(BrowserAction.Focus("snap-9", "@e2"))
        assertTrue(focusJs.contains("el.focus"))
    }
}
