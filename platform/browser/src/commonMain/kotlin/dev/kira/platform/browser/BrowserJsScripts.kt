package dev.kira.platform.browser

import dev.kira.domain.orchestrator.BrowserAction
import dev.kira.domain.orchestrator.BrowserPageSnapshot
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class BrowserJsActionResult(
    val ok: Boolean = false,
    val error: String? = null,
)

/**
 * Shared, deterministic, token-compact `@e1..@e80` accessibility DOM snapshot & action IIFEs
 * executed inside both iOS `WKWebView` and Android `WebView`.
 *
 * Security & token guarantees:
 * - Hard privacy redaction INSIDE JS: `type="password"` and `autocomplete` matching
 *   `cc-*` / `current-password` / `new-password` / `one-time-code` (plus card/OTP fields)
 *   emit `sensitive = true` and `valuePreview = "[REDACTED]"` so secrets never leave the page.
 * - Deterministic EN + AR irreversible-action tagging (`irreversibleHint = true`) for
 *   `type="submit"`, `<form method="POST">` submit controls, and EN/AR action labels.
 * - Strict total serialized snapshot ceiling of 3,500 chars (`visibleTextExcerpt` ~1,200 chars).
 */
object BrowserJsScripts {
    const val MAX_ELEMENTS: Int = 80
    const val MAX_SNAPSHOT_CHARS: Int = 3_500
    const val MAX_VISIBLE_TEXT_CHARS: Int = 1_200

    private val json = Json { ignoreUnknownKeys = true }

    fun snapshotScript(snapshotId: String, maxElements: Int = MAX_ELEMENTS): String {
        val cappedMax = maxElements.coerceIn(1, MAX_ELEMENTS)
        val encodedSnapshotId = json.encodeToString(snapshotId)
        return """
            (function(){
              try {
                var MAX_ELS = $cappedMax;
                var MAX_TOTAL = $MAX_SNAPSHOT_CHARS;
                var MAX_TEXT = $MAX_VISIBLE_TEXT_CHARS;
                var SNAP_ID = $encodedSnapshotId;
                var EN_IRREV = /\b(post|publish|tweet|reply|send|buy|pay|place\s+order|checkout|check\s+out|purchase|confirm|delete|remove|authorize|subscribe|transfer|book|submit)\b/i;
                var AR_IRREV = /(نشر|تغريد|إرسال|ارسال|شراء|دفع|تأكيد|تاكيد|حذف|موافقة|موافقه|إتمام\s*الشراء|اتمام\s*الشراء|طلب)/;
                var SENS_AUTO = /(^|\s)(cc-[a-z-]+|current-password|new-password|one-time-code)(\s|$)/i;
                var SENS_HINT = /(password|passcode|cvv|cvc|card[\s_-]?number|credit[\s_-]?card|debit[\s_-]?card|one[\s-]*time[\s-]*code|\botp\b|كلمة\s*(المرور|السر)|كلمه\s*(المرور|السر)|رقم\s*البطاق|بطاق[ةه]\s*ائتمان|رمز\s*التحقق)/i;
                var PAY_HINT = /(cc-[a-z-]+|card[\s_-]?number|credit[\s_-]?card|debit[\s_-]?card|cvv|cvc|payment|رقم\s*البطاق|بطاق[ةه]\s*ائتمان)/i;

                function clean(s, maxLen) {
                  if (!s) return "";
                  var t = String(s).replace(/\s+/g, " ").trim();
                  return t.length > maxLen ? t.slice(0, maxLen) : t;
                }

                function isVisible(el) {
                  if (!el || el.hidden) return false;
                  if (el.getAttribute && el.getAttribute("aria-hidden") === "true") return false;
                  var tag = (el.tagName || "").toLowerCase();
                  if (tag === "input" && ((el.getAttribute("type") || "").toLowerCase() === "hidden")) return false;
                  var style = window.getComputedStyle ? window.getComputedStyle(el) : null;
                  if (style && (style.display === "none" || style.visibility === "hidden" || parseFloat(style.opacity || "1") === 0)) return false;
                  var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                  if (!rect || rect.width < 1 || rect.height < 1) return false;
                  return true;
                }

                function labelFor(el) {
                  var aria = el.getAttribute("aria-label");
                  if (aria && aria.trim()) return clean(aria, 80);
                  var labelledBy = el.getAttribute("aria-labelledby");
                  if (labelledBy) {
                    var parts = labelledBy.trim().split(/\s+/).map(function(id){
                      var n = document.getElementById(id);
                      return n ? (n.innerText || n.textContent || "") : "";
                    }).join(" ");
                    if (parts.trim()) return clean(parts, 80);
                  }
                  if (el.id) {
                    try {
                      var escapedId = (window.CSS && typeof window.CSS.escape === "function")
                        ? window.CSS.escape(el.id)
                        : el.id.replace(/["\\]/g, "\\$&");
                      var lbl = document.querySelector('label[for="' + escapedId + '"]');
                      if (lbl) {
                        var lt = clean(lbl.innerText || lbl.textContent || "", 80);
                        if (lt) return lt;
                      }
                    } catch (_e) {}
                  }
                  if (el.closest) {
                    var parentLabel = el.closest("label");
                    if (parentLabel) {
                      var plt = clean(parentLabel.innerText || parentLabel.textContent || "", 80);
                      if (plt) return plt;
                    }
                  }
                  var ph = el.getAttribute("placeholder") || el.getAttribute("title") || el.getAttribute("alt");
                  if (ph && ph.trim()) return clean(ph, 80);
                  var tag = (el.tagName || "").toLowerCase();
                  var type = (el.getAttribute("type") || "").toLowerCase();
                  if (tag === "input" && (type === "submit" || type === "button" || type === "reset")) {
                    var iv = clean(el.value || "", 80);
                    if (iv) return iv;
                  }
                  return clean(el.innerText || el.textContent || "", 80);
                }

                function roleOf(el, tag, type) {
                  var explicit = el.getAttribute("role");
                  if (explicit) return clean(explicit, 24).toLowerCase();
                  if (tag === "a") return "link";
                  if (tag === "button") return "button";
                  if (tag === "select") return "combobox";
                  if (tag === "textarea") return "textbox";
                  if (tag === "input") {
                    if (type === "submit" || type === "button" || type === "reset" || type === "image") return "button";
                    if (type === "checkbox") return "checkbox";
                    if (type === "radio") return "radio";
                    if (type === "search") return "searchbox";
                    return "textbox";
                  }
                  if (el.getAttribute("contenteditable") === "true") return "textbox";
                  return tag || "generic";
                }

                function isPostFormSubmit(el, tag, type) {
                  if (type === "submit") return true;
                  var form = el.form || (el.closest ? el.closest("form") : null);
                  if (!form) return false;
                  var method = (form.getAttribute("method") || "get").toLowerCase();
                  if (method !== "post") return false;
                  if (tag === "button" && type !== "button" && type !== "reset") return true;
                  if (tag === "input" && (type === "submit" || type === "image")) return true;
                  return false;
                }

                var oldRefs = document.querySelectorAll("[data-kira-ref]");
                for (var r = 0; r < oldRefs.length; r++) {
                  oldRefs[r].removeAttribute("data-kira-ref");
                }

                var selector = 'a[href],button,input,textarea,select,[role="button"],[role="link"],[role="textbox"],[role="searchbox"],[role="combobox"],[role="checkbox"],[role="radio"],[role="switch"],[role="tab"],[role="menuitem"],[role="option"],[contenteditable="true"]';
                var nodes = document.querySelectorAll(selector);
                var elements = [];
                var hasPasswordField = false;
                var hasPaymentField = !!document.querySelector('iframe[src*="stripe"],iframe[src*="braintree"],iframe[src*="paypal"],iframe[src*="adyen"],iframe[src*="checkout"]');
                var truncated = false;
                var idx = 0;

                for (var i = 0; i < nodes.length; i++) {
                  var el = nodes[i];
                  if (!isVisible(el)) continue;
                  var tag = (el.tagName || "").toLowerCase();
                  var inputType = tag === "input" ? ((el.getAttribute("type") || "text").toLowerCase()) : (tag === "button" ? ((el.getAttribute("type") || "").toLowerCase() || null) : null);
                  var auto = (el.getAttribute("autocomplete") || "").toLowerCase();
                  var metaText = [el.getAttribute("name") || "", el.id || "", el.getAttribute("placeholder") || "", el.getAttribute("aria-label") || ""].join(" ");
                  var isPwd = inputType === "password" || /(current|new)-password/i.test(auto);
                  var isPay = /(^|\s)cc-[a-z-]+/i.test(auto) || PAY_HINT.test(metaText);
                  if (isPwd) hasPasswordField = true;
                  if (isPay) hasPaymentField = true;

                  if (idx >= MAX_ELS) {
                    truncated = true;
                    continue;
                  }
                  idx++;
                  var ref = "e" + idx;
                  el.setAttribute("data-kira-ref", ref);

                  var label = labelFor(el);
                  var sensitive = isPwd || SENS_AUTO.test(auto) || ((tag === "input" || tag === "textarea") && SENS_HINT.test(metaText + " " + label));
                  var valuePreview = null;
                  if (sensitive) {
                    valuePreview = "[REDACTED]";
                  } else if (tag === "input" || tag === "textarea") {
                    if (inputType !== "checkbox" && inputType !== "radio" && inputType !== "submit" && inputType !== "button" && inputType !== "reset") {
                      var v = clean(el.value || "", 60);
                      if (v) valuePreview = v;
                    }
                  } else if (tag === "select" && el.selectedIndex >= 0 && el.options[el.selectedIndex]) {
                    valuePreview = clean(el.options[el.selectedIndex].text || el.value || "", 60);
                  } else if (el.getAttribute("contenteditable") === "true") {
                    var ce = clean(el.innerText || "", 60);
                    if (ce) valuePreview = ce;
                  }

                  var checked = null;
                  if (inputType === "checkbox" || inputType === "radio") {
                    checked = !!el.checked;
                  } else if (el.hasAttribute("aria-checked")) {
                    checked = el.getAttribute("aria-checked") === "true";
                  }

                  var irrev = isPostFormSubmit(el, tag, inputType || "") || EN_IRREV.test(label) || AR_IRREV.test(label);
                  var item = {
                    ref: ref,
                    role: roleOf(el, tag, inputType || ""),
                    tag: tag,
                    label: label,
                    inputType: inputType,
                    valuePreview: valuePreview,
                    disabled: !!el.disabled || el.getAttribute("aria-disabled") === "true",
                    checked: checked,
                    sensitive: sensitive,
                    irreversibleHint: irrev
                  };
                  elements.push(item);
                }

                var rawBodyText = (document.body && (document.body.innerText || document.body.textContent)) ? (document.body.innerText || document.body.textContent) : "";
                var visibleText = clean(rawBodyText, MAX_TEXT);
                var docEl = document.documentElement || document.body;
                var scrollTop = window.pageYOffset || (docEl ? docEl.scrollTop : 0) || 0;
                var maxScroll = Math.max(0, ((docEl ? docEl.scrollHeight : 0) || 0) - (window.innerHeight || 0));
                var scrollPercent = maxScroll > 0 ? Math.min(100, Math.max(0, Math.round((scrollTop / maxScroll) * 100))) : 0;

                var payload = {
                  snapshotId: SNAP_ID,
                  url: String(window.location.href || ""),
                  title: clean(document.title || "", 120),
                  domain: String(window.location.hostname || ""),
                  elements: elements,
                  visibleTextExcerpt: visibleText,
                  truncated: truncated,
                  hasPasswordField: hasPasswordField,
                  hasPaymentField: hasPaymentField,
                  scrollPercent: scrollPercent
                };

                var serialized = JSON.stringify(payload);
                if (serialized.length > MAX_TOTAL) {
                  payload.truncated = true;
                  while (serialized.length > MAX_TOTAL && payload.visibleTextExcerpt.length > 240) {
                    payload.visibleTextExcerpt = payload.visibleTextExcerpt.slice(0, Math.max(240, payload.visibleTextExcerpt.length - 200));
                    serialized = JSON.stringify(payload);
                  }
                  while (serialized.length > MAX_TOTAL && payload.elements.length > 5) {
                    payload.elements.pop();
                    serialized = JSON.stringify(payload);
                  }
                  if (serialized.length > MAX_TOTAL) {
                    var overflow = serialized.length - MAX_TOTAL + 8;
                    payload.visibleTextExcerpt = payload.visibleTextExcerpt.slice(0, Math.max(0, payload.visibleTextExcerpt.length - overflow));
                    serialized = JSON.stringify(payload);
                  }
                }
                return serialized;
              } catch (err) {
                return JSON.stringify({ error: String(err && err.message ? err.message : err) });
              }
            })();
        """.trimIndent()
    }

    fun actionScript(action: BrowserAction): String = when (action) {
        is BrowserAction.Click -> {
            val ref = json.encodeToString(action.ref.trim().removePrefix("@"))
            """
                (function(){
                  try {
                    var el = document.querySelector('[data-kira-ref=' + JSON.stringify($ref) + ']');
                    if (!el) return JSON.stringify({ ok: false, error: "ref_not_found" });
                    if (el.scrollIntoView) el.scrollIntoView({ block: "center", inline: "nearest" });
                    if (el.focus) el.focus();
                    el.click();
                    return JSON.stringify({ ok: true });
                  } catch (err) {
                    return JSON.stringify({ ok: false, error: String(err && err.message ? err.message : err) });
                  }
                })();
            """.trimIndent()
        }
        is BrowserAction.Type -> {
            val ref = json.encodeToString(action.ref.trim().removePrefix("@"))
            val text = json.encodeToString(action.text)
            val submit = if (action.submit) "true" else "false"
            """
                (function(){
                  try {
                    var el = document.querySelector('[data-kira-ref=' + JSON.stringify($ref) + ']');
                    if (!el) return JSON.stringify({ ok: false, error: "ref_not_found" });
                    var type = (el.getAttribute("type") || "").toLowerCase();
                    var auto = (el.getAttribute("autocomplete") || "").toLowerCase();
                    if (type === "password" || /(^|\s)(cc-[a-z-]+|current-password|new-password|one-time-code)(\s|$)/i.test(auto)) {
                      return JSON.stringify({ ok: false, error: "sensitive_field_blocked" });
                    }
                    if (el.scrollIntoView) el.scrollIntoView({ block: "center", inline: "nearest" });
                    if (el.focus) el.focus();
                    var val = $text;
                    if (el.getAttribute("contenteditable") === "true") {
                      el.innerText = val;
                    } else {
                      var proto = el.tagName === "TEXTAREA" ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                      var setter = Object.getOwnPropertyDescriptor(proto, "value");
                      if (setter && setter.set) setter.set.call(el, val); else el.value = val;
                    }
                    el.dispatchEvent(new Event("input", { bubbles: true }));
                    el.dispatchEvent(new Event("change", { bubbles: true }));
                    if ($submit) {
                      el.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", code: "Enter", keyCode: 13, bubbles: true }));
                      if (el.form && el.form.requestSubmit) { el.form.requestSubmit(); }
                    }
                    return JSON.stringify({ ok: true });
                  } catch (err) {
                    return JSON.stringify({ ok: false, error: String(err && err.message ? err.message : err) });
                  }
                })();
            """.trimIndent()
        }
        is BrowserAction.Select -> {
            val ref = json.encodeToString(action.ref.trim().removePrefix("@"))
            val value = json.encodeToString(action.value)
            """
                (function(){
                  try {
                    var el = document.querySelector('[data-kira-ref=' + JSON.stringify($ref) + ']');
                    if (!el || (el.tagName || "").toLowerCase() !== "select") {
                      return JSON.stringify({ ok: false, error: "select_ref_not_found" });
                    }
                    var target = $value;
                    var matched = false;
                    for (var i = 0; i < el.options.length; i++) {
                      var opt = el.options[i];
                      if (opt.value === target || (opt.text || "").trim().toLowerCase() === String(target).trim().toLowerCase()) {
                        el.selectedIndex = i;
                        matched = true;
                        break;
                      }
                    }
                    if (!matched) return JSON.stringify({ ok: false, error: "option_not_found" });
                    el.dispatchEvent(new Event("input", { bubbles: true }));
                    el.dispatchEvent(new Event("change", { bubbles: true }));
                    return JSON.stringify({ ok: true });
                  } catch (err) {
                    return JSON.stringify({ ok: false, error: String(err && err.message ? err.message : err) });
                  }
                })();
            """.trimIndent()
        }
        is BrowserAction.Scroll -> {
            val dir = json.encodeToString(action.direction.trim().lowercase())
            val px = action.pixels.coerceIn(50, 3_000)
            """
                (function(){
                  try {
                    var d = $dir;
                    if (d === "top") window.scrollTo(0, 0);
                    else if (d === "bottom") window.scrollTo(0, (document.documentElement || document.body).scrollHeight || 0);
                    else if (d === "up") window.scrollBy(0, -$px);
                    else window.scrollBy(0, $px);
                    return JSON.stringify({ ok: true });
                  } catch (err) {
                    return JSON.stringify({ ok: false, error: String(err && err.message ? err.message : err) });
                  }
                })();
            """.trimIndent()
        }
        is BrowserAction.PressEnter -> {
            val ref = json.encodeToString(action.ref.trim().removePrefix("@"))
            """
                (function(){
                  try {
                    var el = document.querySelector('[data-kira-ref=' + JSON.stringify($ref) + ']');
                    if (!el) return JSON.stringify({ ok: false, error: "ref_not_found" });
                    if (el.focus) el.focus();
                    el.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", code: "Enter", keyCode: 13, bubbles: true }));
                    el.dispatchEvent(new KeyboardEvent("keypress", { key: "Enter", code: "Enter", keyCode: 13, bubbles: true }));
                    el.dispatchEvent(new KeyboardEvent("keyup", { key: "Enter", code: "Enter", keyCode: 13, bubbles: true }));
                    if (el.form && el.form.requestSubmit) { el.form.requestSubmit(); }
                    return JSON.stringify({ ok: true });
                  } catch (err) {
                    return JSON.stringify({ ok: false, error: String(err && err.message ? err.message : err) });
                  }
                })();
            """.trimIndent()
        }
    }

    /** Parses the JSON string emitted by [snapshotScript] and runs Kotlin-side safety enrichment. */
    fun parseSnapshotJson(rawJson: String): BrowserPageSnapshot? = runCatching {
        val snap = json.decodeFromString<BrowserPageSnapshot>(rawJson)
        BrowserActionClassifier.enrichSnapshot(snap)
    }.getOrNull()

    fun parseActionResultJson(rawJson: String): BrowserJsActionResult = runCatching {
        json.decodeFromString<BrowserJsActionResult>(rawJson)
    }.getOrDefault(BrowserJsActionResult(ok = false, error = "malformed action result"))
}
