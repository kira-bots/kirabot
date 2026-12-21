package dev.kira.platform.browser

import dev.kira.domain.orchestrator.BrowserAction
import dev.kira.domain.orchestrator.BrowserPageSnapshot
import dev.kira.domain.orchestrator.BrowserSnapshotOptions
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class BrowserJsActionResult(
    val ok: Boolean = false,
    val error: String? = null,
)

/**
 * Shared, deterministic, modal-aware `@e1..@e80` accessibility DOM snapshot & SPA action IIFEs
 * executed inside both iOS `WKWebView` and Android `WebView`.
 *
 * Key guarantees:
 * - Active Modal / Dialog priority: detects top-most `[role="dialog"]`, `[aria-modal="true"]`,
 *   `dialog[open]`, `[role="alertdialog"]`, or fixed overlay portals (e.g. X/Facebook compose modals
 *   appended at the bottom of `<body>`) and extracts their elements & visible text FIRST.
 * - Inert / Occluded filtering: skips elements inside ancestor `[aria-hidden="true"]`, `[inert]`,
 *   hidden styles, zero-area rects, or background controls visually covered by a modal backdrop
 *   via `document.elementFromPoint(cx, cy)`.
 * - Generous 24,000-char JSON budget so `max_elements: 80` genuinely returns up to 80 elements
 *   plus up to 2,400 chars of active-layer `visibleTextExcerpt` without premature 17-item truncation.
 * - Rich SPA support: captures `data-testid`, `aria-expanded`, `contenteditable="true"`, and
 *   dispatches React/Draft.js/Lexical-compatible `beforeinput` + `execCommand("insertText")` events.
 * - Hard privacy redaction INSIDE JS: `type="password"` and `autocomplete` matching
 *   `cc-*` / `current-password` / `new-password` / `one-time-code` emit `sensitive = true`
 *   and `valuePreview = "[REDACTED]"`.
 */
object BrowserJsScripts {
    const val MAX_ELEMENTS: Int = 80
    const val MAX_SNAPSHOT_CHARS: Int = 24_000
    const val MAX_VISIBLE_TEXT_CHARS: Int = 2_400

    private val json = Json { ignoreUnknownKeys = true }

    fun snapshotScript(
        snapshotId: String,
        maxElements: Int = MAX_ELEMENTS,
    ): String = snapshotScript(snapshotId, BrowserSnapshotOptions(maxElements = maxElements))

    fun snapshotScript(
        snapshotId: String,
        options: BrowserSnapshotOptions,
    ): String {
        val cappedMax = options.maxElements.coerceIn(1, MAX_ELEMENTS)
        val requestedBatch = options.batch?.coerceAtLeast(1)
        val safeOffset = if (requestedBatch != null) (requestedBatch - 1) * cappedMax else options.offset.coerceAtLeast(0)
        val encodedSnapshotId = json.encodeToString(snapshotId)
        val encodedQuery = json.encodeToString(options.query?.trim()?.takeIf { it.isNotEmpty() } ?: "")
        val encodedSelector = json.encodeToString(options.selector?.trim()?.takeIf { it.isNotEmpty() } ?: "")
        return """
            (function(){
              try {
                var MAX_ELS = $cappedMax;
                var OFFSET = $safeOffset;
                var QUERY = ($encodedQuery).toLowerCase();
                var SCOPE_SEL = $encodedSelector;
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

                function hasInertOrHiddenAncestor(el) {
                  var cur = el;
                  while (cur && cur !== document.body && cur !== document.documentElement) {
                    if (cur.hidden) return true;
                    if (cur.hasAttribute && (cur.hasAttribute("inert") || cur.getAttribute("aria-hidden") === "true")) return true;
                    cur = cur.parentElement;
                  }
                  return false;
                }

                function isVisible(el) {
                  if (!el || hasInertOrHiddenAncestor(el)) return false;
                  var tag = (el.tagName || "").toLowerCase();
                  if (tag === "input" && ((el.getAttribute("type") || "").toLowerCase() === "hidden")) return false;
                  var style = window.getComputedStyle ? window.getComputedStyle(el) : null;
                  if (style && (style.display === "none" || style.visibility === "hidden" || parseFloat(style.opacity || "1") === 0)) return false;
                  var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                  if (!rect || rect.width < 1 || rect.height < 1) return false;
                  return true;
                }

                function findActiveModal() {
                  var candidates = Array.prototype.slice.call(
                    document.querySelectorAll('[aria-modal="true"],[role="dialog"],[role="alertdialog"],dialog[open]')
                  );
                  var best = null;
                  var bestZ = -1;
                  for (var i = 0; i < candidates.length; i++) {
                    var c = candidates[i];
                    if (!isVisible(c)) continue;
                    var r = c.getBoundingClientRect();
                    if (r.width < 80 || r.height < 60) continue;
                    var zRaw = window.getComputedStyle ? window.getComputedStyle(c).zIndex : "0";
                    var z = parseInt(zRaw, 10);
                    if (isNaN(z)) z = 0;
                    if (!best || z >= bestZ) {
                      best = c;
                      bestZ = z;
                    }
                  }
                  if (best) return best;
                  // Fallback: detect topmost fixed portal overlay containing interactive controls (e.g. X/React portals)
                  var bodyChildren = document.body ? document.body.children : [];
                  var vw = window.innerWidth || 390;
                  var vh = window.innerHeight || 844;
                  for (var j = bodyChildren.length - 1; j >= 0; j--) {
                    var child = bodyChildren[j];
                    if (!isVisible(child)) continue;
                    var st = window.getComputedStyle ? window.getComputedStyle(child) : null;
                    if (!st || (st.position !== "fixed" && st.position !== "absolute")) continue;
                    var cz = parseInt(st.zIndex, 10);
                    if (isNaN(cz) || cz < 10) continue;
                    var cr = child.getBoundingClientRect();
                    if (cr.width >= vw * 0.6 && cr.height >= vh * 0.35 && child.querySelector('textarea,[contenteditable="true"],button,input')) {
                      return child;
                    }
                  }
                  return null;
                }

                function isOccludedByModal(el, activeModal) {
                  if (!activeModal || activeModal.contains(el)) return false;
                  if (!document.elementFromPoint) return true;
                  var rect = el.getBoundingClientRect();
                  var vw = window.innerWidth || 390;
                  var vh = window.innerHeight || 844;
                  var cx = Math.max(1, Math.min(vw - 1, rect.left + rect.width / 2));
                  var cy = Math.max(1, Math.min(vh - 1, rect.top + rect.height / 2));
                  if (rect.bottom < 0 || rect.top > vh || rect.right < 0 || rect.left > vw) return true;
                  var topEl = document.elementFromPoint(cx, cy);
                  if (!topEl) return true;
                  if (topEl === el || el.contains(topEl) || topEl.contains(el)) return false;
                  return true;
                }

                function labelFor(el) {
                  var aria = el.getAttribute("aria-label");
                  if (aria && aria.trim()) return clean(aria, 90);
                  var labelledBy = el.getAttribute("aria-labelledby");
                  if (labelledBy) {
                    var parts = labelledBy.trim().split(/\s+/).map(function(id){
                      var n = document.getElementById(id);
                      return n ? (n.innerText || n.textContent || "") : "";
                    }).join(" ");
                    if (parts.trim()) return clean(parts, 90);
                  }
                  if (el.id) {
                    try {
                      var escapedId = (window.CSS && typeof window.CSS.escape === "function")
                        ? window.CSS.escape(el.id)
                        : el.id.replace(/["\\]/g, "\\$&");
                      var lbl = document.querySelector('label[for="' + escapedId + '"]');
                      if (lbl) {
                        var lt = clean(lbl.innerText || lbl.textContent || "", 90);
                        if (lt) return lt;
                      }
                    } catch (_e) {}
                  }
                  if (el.closest) {
                    var parentLabel = el.closest("label");
                    if (parentLabel) {
                      var plt = clean(parentLabel.innerText || parentLabel.textContent || "", 90);
                      if (plt) return plt;
                    }
                  }
                  var ph = el.getAttribute("placeholder") || el.getAttribute("data-placeholder") || el.getAttribute("title") || el.getAttribute("alt");
                  if (ph && ph.trim()) return clean(ph, 90);
                  var tag = (el.tagName || "").toLowerCase();
                  var type = (el.getAttribute("type") || "").toLowerCase();
                  if (tag === "input" && (type === "submit" || type === "button" || type === "reset")) {
                    var iv = clean(el.value || "", 90);
                    if (iv) return iv;
                  }
                  var inner = clean(el.innerText || el.textContent || "", 90);
                  if (inner) return inner;
                  var tid = el.getAttribute("data-testid");
                  return tid ? clean(tid, 60) : "";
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
                  var ce = el.getAttribute("contenteditable");
                  if (ce === "true" || ce === "") return "textbox";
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

                var interactiveSelector = 'a[href],button,input,textarea,select,summary,[role="button"],[role="link"],[role="textbox"],[role="searchbox"],[role="combobox"],[role="checkbox"],[role="radio"],[role="switch"],[role="tab"],[role="menuitem"],[role="option"],[contenteditable="true"],[contenteditable=""],[data-testid][tabindex]';
                var explicitScope = null;
                if (SCOPE_SEL) {
                  try { explicitScope = document.querySelector(SCOPE_SEL); } catch (_e) {}
                }
                var activeModal = explicitScope ? null : findActiveModal();
                var activeModalTitle = null;
                if (activeModal) {
                  activeModalTitle = clean(
                    activeModal.getAttribute("aria-label") ||
                    (activeModal.querySelector("h1,h2,h3,[role='heading']") ? activeModal.querySelector("h1,h2,h3,[role='heading']").innerText : "") ||
                    "Active modal",
                    80
                  );
                }

                var orderedNodes = [];
                var seen = [];
                function pushUnique(nodeList) {
                  for (var k = 0; k < nodeList.length; k++) {
                    var n = nodeList[k];
                    if (seen.indexOf(n) === -1) {
                      seen.push(n);
                      orderedNodes.push(n);
                    }
                  }
                }
                if (explicitScope) {
                  pushUnique(explicitScope.querySelectorAll(interactiveSelector));
                } else if (activeModal) {
                  pushUnique(activeModal.querySelectorAll(interactiveSelector));
                  // Only append non-occluded elements outside modal if any remain unblocked.
                  var pageNodes = document.querySelectorAll(interactiveSelector);
                  for (var p = 0; p < pageNodes.length; p++) {
                    var pn = pageNodes[p];
                    if (seen.indexOf(pn) !== -1) continue;
                    if (!isOccludedByModal(pn, activeModal)) {
                      seen.push(pn);
                      orderedNodes.push(pn);
                    }
                  }
                } else {
                  pushUnique(document.querySelectorAll(interactiveSelector));
                }

                var hasPasswordField = false;
                var hasPaymentField = !!document.querySelector('iframe[src*="stripe"],iframe[src*="braintree"],iframe[src*="paypal"],iframe[src*="adyen"],iframe[src*="checkout"]');
                var matchedNodes = [];

                for (var i = 0; i < orderedNodes.length; i++) {
                  var el = orderedNodes[i];
                  if (!isVisible(el)) continue;
                  var tag = (el.tagName || "").toLowerCase();
                  var inputType = tag === "input" ? ((el.getAttribute("type") || "text").toLowerCase()) : (tag === "button" ? ((el.getAttribute("type") || "").toLowerCase() || null) : null);
                  var auto = (el.getAttribute("autocomplete") || "").toLowerCase();
                  var testId = el.getAttribute("data-testid");
                  var metaText = [el.getAttribute("name") || "", el.id || "", el.getAttribute("placeholder") || "", el.getAttribute("aria-label") || "", testId || ""].join(" ");
                  var isPwd = inputType === "password" || /(current|new)-password/i.test(auto);
                  var isPay = /(^|\s)cc-[a-z-]+/i.test(auto) || PAY_HINT.test(metaText);
                  if (isPwd) hasPasswordField = true;
                  if (isPay) hasPaymentField = true;

                  var label = labelFor(el);
                  var role = roleOf(el, tag, inputType || "");
                  var sensitive = isPwd || SENS_AUTO.test(auto) || ((tag === "input" || tag === "textarea") && SENS_HINT.test(metaText + " " + label));
                  var valuePreview = null;
                  if (sensitive) {
                    valuePreview = "[REDACTED]";
                  } else if (tag === "input" || tag === "textarea") {
                    if (inputType !== "checkbox" && inputType !== "radio" && inputType !== "submit" && inputType !== "button" && inputType !== "reset") {
                      var v = clean(el.value || "", 80);
                      if (v) valuePreview = v;
                    }
                  } else if (tag === "select" && el.selectedIndex >= 0 && el.options[el.selectedIndex]) {
                    valuePreview = clean(el.options[el.selectedIndex].text || el.value || "", 80);
                  } else if (el.getAttribute("contenteditable") === "true" || el.getAttribute("contenteditable") === "") {
                    var ceVal = clean(el.innerText || el.textContent || "", 80);
                    if (ceVal) valuePreview = ceVal;
                  }

                  if (QUERY) {
                    var hay = [label, role, tag, testId || "", valuePreview || ""].join(" ").toLowerCase();
                    if (hay.indexOf(QUERY) === -1) continue;
                  }

                  matchedNodes.push({
                    el: el,
                    tag: tag,
                    inputType: inputType,
                    label: label,
                    role: role,
                    testId: testId ? clean(testId, 50) : null,
                    sensitive: sensitive,
                    valuePreview: valuePreview,
                    inModal: !!(activeModal && activeModal.contains(el))
                  });
                }

                var totalElements = matchedNodes.length;
                var totalBatches = Math.max(1, Math.ceil(totalElements / MAX_ELS));
                var currentBatch = Math.min(totalBatches, Math.floor(OFFSET / MAX_ELS) + 1);
                var effectiveOffset = Math.min(OFFSET, Math.max(0, (totalBatches - 1) * MAX_ELS));
                var batchIndex = [];
                if (totalBatches > 1) {
                  var maxIndexBatches = Math.min(totalBatches, 10);
                  for (var b = 0; b < maxIndexBatches; b++) {
                    var bStart = b * MAX_ELS;
                    var bEnd = Math.min(totalElements, bStart + MAX_ELS);
                    var hasModal = false;
                    var hasInput = false;
                    var hasNav = false;
                    var sampleLabels = [];
                    for (var bi = bStart; bi < bEnd; bi++) {
                      var bn = matchedNodes[bi];
                      if (bn.inModal) hasModal = true;
                      if (bn.role === "textbox" || bn.role === "searchbox" || bn.tag === "textarea" || bn.tag === "input") hasInput = true;
                      if (bn.role === "link" || bn.role === "tab") hasNav = true;
                      if (bn.label && sampleLabels.length < 3 && sampleLabels.indexOf(bn.label) === -1) {
                        sampleLabels.push(clean(bn.label, 24));
                      }
                    }
                    var region = hasModal ? "Modal" : (hasInput ? "Inputs/Composer" : (b === 0 && hasNav ? "Header/Nav" : "Content/Actions"));
                    var hint = "Batch " + (b + 1) + " (" + (bStart + 1) + "-" + bEnd + "): " + region + (sampleLabels.length ? " · " + sampleLabels.join(", ") : "");
                    batchIndex.push(hint);
                  }
                }
                var elements = [];
                var truncated = (effectiveOffset + MAX_ELS) < totalElements;
                var sliceEnd = Math.min(totalElements, effectiveOffset + MAX_ELS);
                for (var s = effectiveOffset; s < sliceEnd; s++) {
                  var m = matchedNodes[s];
                  var el2 = m.el;
                  var ref = "e" + (elements.length + 1);
                  el2.setAttribute("data-kira-ref", ref);

                  var checked = null;
                  if (m.inputType === "checkbox" || m.inputType === "radio") {
                    checked = !!el2.checked;
                  } else if (el2.hasAttribute("aria-checked")) {
                    checked = el2.getAttribute("aria-checked") === "true";
                  }
                  var expanded = el2.hasAttribute("aria-expanded") ? (el2.getAttribute("aria-expanded") === "true") : null;
                  var irrev = isPostFormSubmit(el2, m.tag, m.inputType || "") || EN_IRREV.test(m.label) || AR_IRREV.test(m.label) || (m.testId && /tweetButton|postButton|submit/i.test(m.testId));

                  var item = {
                    ref: ref,
                    role: m.role,
                    tag: m.tag,
                    label: m.label,
                    inputType: m.inputType,
                    valuePreview: m.valuePreview,
                    disabled: !!el2.disabled || el2.getAttribute("aria-disabled") === "true",
                    checked: checked,
                    sensitive: m.sensitive,
                    irreversibleHint: !!irrev,
                    testId: m.testId,
                    expanded: expanded,
                    inModal: m.inModal
                  };
                  elements.push(item);
                }

                var primaryTextNode = explicitScope || activeModal || document.body;
                var primaryText = (primaryTextNode && (primaryTextNode.innerText || primaryTextNode.textContent)) ? clean(primaryTextNode.innerText || primaryTextNode.textContent, MAX_TEXT) : "";
                var visibleText = primaryText;
                if (activeModal && primaryText.length < MAX_TEXT / 2 && document.body) {
                  var bgText = clean(document.body.innerText || document.body.textContent || "", MAX_TEXT - primaryText.length - 16);
                  if (bgText && bgText !== primaryText) {
                    visibleText = clean(primaryText + " | " + bgText, MAX_TEXT);
                  }
                }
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
                  scrollPercent: scrollPercent,
                  activeModalTitle: activeModalTitle,
                  totalElements: totalElements,
                  offset: effectiveOffset,
                  batch: currentBatch,
                  totalBatches: totalBatches,
                  batchIndex: batchIndex
                };

                var serialized = JSON.stringify(payload);
                if (serialized.length > MAX_TOTAL) {
                  payload.truncated = true;
                  while (serialized.length > MAX_TOTAL && payload.visibleTextExcerpt.length > 400) {
                    payload.visibleTextExcerpt = payload.visibleTextExcerpt.slice(0, Math.max(400, payload.visibleTextExcerpt.length - 300));
                    serialized = JSON.stringify(payload);
                  }
                  while (serialized.length > MAX_TOTAL && payload.elements.length > 10) {
                    payload.elements.pop();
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
                    try {
                      el.dispatchEvent(new PointerEvent("pointerdown", { bubbles: true, cancelable: true }));
                      el.dispatchEvent(new MouseEvent("mousedown", { bubbles: true, cancelable: true }));
                      el.dispatchEvent(new PointerEvent("pointerup", { bubbles: true, cancelable: true }));
                      el.dispatchEvent(new MouseEvent("mouseup", { bubbles: true, cancelable: true }));
                    } catch (_e) {}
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
                    var ce = el.getAttribute("contenteditable");
                    if (ce === "true" || ce === "" || el.isContentEditable) {
                      // React / Draft.js / Lexical compatible rich-text input insertion.
                      try {
                        var sel = window.getSelection();
                        var range = document.createRange();
                        range.selectNodeContents(el);
                        sel.removeAllRanges();
                        sel.addRange(range);
                      } catch (_selErr) {}
                      try {
                        el.dispatchEvent(new InputEvent("beforeinput", { inputType: "insertText", data: val, bubbles: true, cancelable: true }));
                      } catch (_biErr) {}
                      var inserted = false;
                      try {
                        inserted = document.execCommand("insertText", false, val);
                      } catch (_ecErr) {}
                      if (!inserted || (el.innerText || el.textContent || "").indexOf(val) === -1) {
                        el.textContent = val;
                        try {
                          el.dispatchEvent(new InputEvent("input", { inputType: "insertText", data: val, bubbles: true }));
                        } catch (_ieErr) {
                          el.dispatchEvent(new Event("input", { bubbles: true }));
                        }
                      }
                    } else {
                      var proto = el.tagName === "TEXTAREA" ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                      var setter = Object.getOwnPropertyDescriptor(proto, "value");
                      if (setter && setter.set) setter.set.call(el, val); else el.value = val;
                      el.dispatchEvent(new Event("input", { bubbles: true }));
                    }
                    el.dispatchEvent(new Event("change", { bubbles: true }));
                    if ($submit) {
                      el.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", code: "Enter", keyCode: 13, bubbles: true }));
                      el.dispatchEvent(new KeyboardEvent("keyup", { key: "Enter", code: "Enter", keyCode: 13, bubbles: true }));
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
                      if (el.options[i].value === target || (el.options[i].text || "").trim().toLowerCase() === target.trim().toLowerCase()) {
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
                    if (d === "top") window.scrollTo({ top: 0, behavior: "instant" });
                    else if (d === "bottom") window.scrollTo({ top: document.documentElement.scrollHeight || 99999, behavior: "instant" });
                    else if (d === "up") window.scrollBy({ top: -$px, behavior: "instant" });
                    else window.scrollBy({ top: $px, behavior: "instant" });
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
                    el.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", code: "Enter", keyCode: 13, bubbles: true, cancelable: true }));
                    el.dispatchEvent(new KeyboardEvent("keypress", { key: "Enter", code: "Enter", keyCode: 13, bubbles: true, cancelable: true }));
                    el.dispatchEvent(new KeyboardEvent("keyup", { key: "Enter", code: "Enter", keyCode: 13, bubbles: true }));
                    if (el.form && el.form.requestSubmit) { el.form.requestSubmit(); }
                    return JSON.stringify({ ok: true });
                  } catch (err) {
                    return JSON.stringify({ ok: false, error: String(err && err.message ? err.message : err) });
                  }
                })();
            """.trimIndent()
        }
        is BrowserAction.PressKey -> {
            val ref = json.encodeToString(action.ref?.trim()?.removePrefix("@") ?: "")
            val keySpec = json.encodeToString(action.key.trim())
            """
                (function(){
                  try {
                    var refId = $ref;
                    var el = refId ? document.querySelector('[data-kira-ref=' + JSON.stringify(refId) + ']') : (document.activeElement || document.body);
                    if (refId && !el) return JSON.stringify({ ok: false, error: "ref_not_found" });
                    if (el && el.focus) el.focus();
                    var parts = ($keySpec).split("+");
                    var mainKey = parts[parts.length - 1] || "Enter";
                    var lowerParts = parts.map(function(p){ return p.trim().toLowerCase(); });
                    var opts = {
                      key: mainKey,
                      code: mainKey.length === 1 ? ("Key" + mainKey.toUpperCase()) : mainKey,
                      ctrlKey: lowerParts.indexOf("control") !== -1 || lowerParts.indexOf("ctrl") !== -1,
                      metaKey: lowerParts.indexOf("meta") !== -1 || lowerParts.indexOf("cmd") !== -1 || lowerParts.indexOf("command") !== -1,
                      shiftKey: lowerParts.indexOf("shift") !== -1,
                      altKey: lowerParts.indexOf("alt") !== -1,
                      bubbles: true,
                      cancelable: true
                    };
                    var target = el || document.body;
                    target.dispatchEvent(new KeyboardEvent("keydown", opts));
                    target.dispatchEvent(new KeyboardEvent("keypress", opts));
                    target.dispatchEvent(new KeyboardEvent("keyup", opts));
                    return JSON.stringify({ ok: true });
                  } catch (err) {
                    return JSON.stringify({ ok: false, error: String(err && err.message ? err.message : err) });
                  }
                })();
            """.trimIndent()
        }
        is BrowserAction.Focus -> {
            val ref = json.encodeToString(action.ref.trim().removePrefix("@"))
            """
                (function(){
                  try {
                    var el = document.querySelector('[data-kira-ref=' + JSON.stringify($ref) + ']');
                    if (!el) return JSON.stringify({ ok: false, error: "ref_not_found" });
                    if (el.scrollIntoView) el.scrollIntoView({ block: "center", inline: "nearest" });
                    if (el.focus) el.focus();
                    return JSON.stringify({ ok: true });
                  } catch (err) {
                    return JSON.stringify({ ok: false, error: String(err && err.message ? err.message : err) });
                  }
                })();
            """.trimIndent()
        }
        is BrowserAction.Wait -> {
            """(function(){ return JSON.stringify({ ok: true }); })();"""
        }
    }

    fun parseSnapshotJson(raw: String): BrowserPageSnapshot? =
        runCatching { json.decodeFromString<BrowserPageSnapshot>(raw) }
            .getOrNull()
            ?.let(BrowserActionClassifier::enrichSnapshot)

    fun parseActionResultJson(raw: String): BrowserJsActionResult =
        runCatching { json.decodeFromString<BrowserJsActionResult>(raw) }
            .getOrElse { BrowserJsActionResult(ok = false, error = "invalid_action_json") }
}
