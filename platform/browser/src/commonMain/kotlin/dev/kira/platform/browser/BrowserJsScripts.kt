package dev.kira.platform.browser

import dev.kira.domain.orchestrator.BrowserAction
import dev.kira.domain.orchestrator.BrowserActionClassifier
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
 * Shared, deterministic, web-wide multi-root `@e1..@e80` DOM snapshot & SPA action IIFEs executed inside
 * both iOS `WKWebView` and Android `WebView`.
 *
 * Key guarantees (strictly generic across all websites — zero site-specific selectors or hacks):
 * - **Universal multi-root traversal**: recursively traverses the main document, all accessible same-origin
 *   `<iframe>` / `<frame>` documents (including dynamic/`about:blank`/`srcdoc` iframes), and all open Shadow DOM
 *   roots (`el.shadowRoot`), assigning unified `@eN` refs via `window.__kiraRefMap` so `click`/`type`/`select`/
 *   `press_enter`/`press_key`/`focus` operate seamlessly across iframe and shadow boundaries.
 * - **Cross-origin iframe landmarks**: emits explicit `[iframe]` landmark elements for visible cross-origin iframes.
 * - **Resilient visibility & occlusion**: supports `display: contents` wrappers via `getClientRects()` / child
 *   bounds, evaluates `elementFromPoint` inside each element's own `ownerDocument` / `ShadowRoot` + enclosing host
 *   frame visibility, and ensures misapplied `aria-hidden="true"` on full-viewport shells cannot starve the page.
 * - **Strict modal detection**: only scopes as `active_modal` when a genuine dialog/bounded overlay actually
 *   contains visible interactive elements (never classifies full-screen SPA shells as modals, and never emits a
 *   stray leading `"| "` in `visibleTextExcerpt`).
 * - **Accurate `selector` scoping**: evaluates `querySelectorAll(selector)` across all collected roots and returns
 *   explicit `selectorMatched: false, matchedRoots: 0, elements: []` when 0 matches exist (never silently falls back).
 * - **Hard privacy redaction INSIDE JS**: `type="password"` and `autocomplete` matching `cc-*` / `current-password` /
 *   `new-password` / `one-time-code` emit `sensitive = true` and `valuePreview = "[REDACTED]"`.
 */
object BrowserJsScripts {
    const val MAX_ELEMENTS: Int = 80
    const val MAX_SNAPSHOT_CHARS: Int = 24_000
    const val MAX_VISIBLE_TEXT_CHARS: Int = 2_400

    private val json = Json { ignoreUnknownKeys = true }

    private const val RESOLVE_REF_JS = """
                function findRefAcrossRoots(root, refId, visited) {
                  if (!root || visited.indexOf(root) !== -1) return null;
                  visited.push(root);
                  try {
                    var direct = root.querySelector('[data-kira-ref=' + JSON.stringify(refId) + ']');
                    if (direct) return direct;
                  } catch (_qErr) {}
                  try {
                    var all = root.querySelectorAll ? root.querySelectorAll('*') : [];
                    for (var i = 0; i < all.length; i++) {
                      var node = all[i];
                      if (node.shadowRoot) {
                        var hitS = findRefAcrossRoots(node.shadowRoot, refId, visited);
                        if (hitS) return hitS;
                      }
                      var tag = (node.tagName || "").toLowerCase();
                      if (tag === "iframe" || tag === "frame") {
                        try {
                          var fdoc = node.contentDocument;
                          if (fdoc) {
                            var hitF = findRefAcrossRoots(fdoc, refId, visited);
                            if (hitF) return hitF;
                          }
                        } catch (_fErr) {}
                      }
                    }
                  } catch (_wErr) {}
                  return null;
                }
                function resolveKiraRef(refId) {
                  try {
                    if (window.__kiraRefMap && window.__kiraRefMap[refId]) {
                      var cached = window.__kiraRefMap[refId];
                      if (cached && cached.isConnected !== false) return cached;
                    }
                  } catch (_mErr) {}
                  return findRefAcrossRoots(document, refId, []);
                }
    """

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
                var INTERACTIVE_SEL = 'a[href],button,input,textarea,select,summary,[role="button"],[role="link"],[role="textbox"],[role="searchbox"],[role="combobox"],[role="checkbox"],[role="radio"],[role="switch"],[role="tab"],[role="menuitem"],[role="option"],[contenteditable="true"],[contenteditable=""],[data-testid][tabindex]';
                var DIALOG_SEL = '[aria-modal="true"],[role="dialog"],[role="alertdialog"],dialog[open]';

                var diag = {
                  rawCandidates: 0,
                  droppedAriaHidden: 0,
                  droppedZeroRect: 0,
                  droppedOccluded: 0,
                  iframesTraversed: 0,
                  shadowRootsTraversed: 0,
                  crossOriginIframes: 0,
                  ariaHiddenFallbackUsed: false
                };

                function clean(s, maxLen) {
                  if (!s) return "";
                  var t = String(s).replace(/\s+/g, " ").trim();
                  return t.length > maxLen ? t.slice(0, maxLen) : t;
                }

                function winOf(node) {
                  try {
                    var doc = node && node.ownerDocument ? node.ownerDocument : document;
                    return (doc && doc.defaultView) ? doc.defaultView : window;
                  } catch (_e) { return window; }
                }

                function getStyle(el) {
                  try {
                    var w = winOf(el);
                    return w && w.getComputedStyle ? w.getComputedStyle(el) : null;
                  } catch (_e) { return null; }
                }

                function effectiveRect(el) {
                  if (!el || !el.getBoundingClientRect) return null;
                  var r = el.getBoundingClientRect();
                  if (r && r.width >= 1 && r.height >= 1) return r;
                  var st = getStyle(el);
                  if (st && st.display === "contents") {
                    try {
                      if (el.getClientRects) {
                        var crs = el.getClientRects();
                        for (var i = 0; i < crs.length; i++) {
                          if (crs[i].width >= 1 && crs[i].height >= 1) return crs[i];
                        }
                      }
                      var kids = el.children || [];
                      for (var k = 0; k < kids.length; k++) {
                        var kr = effectiveRect(kids[k]);
                        if (kr && kr.width >= 1 && kr.height >= 1) return kr;
                      }
                    } catch (_e) {}
                  }
                  return r;
                }

                function isFullViewportShell(el) {
                  try {
                    var w = winOf(el);
                    var vw = (w && w.innerWidth) || 390;
                    var vh = (w && w.innerHeight) || 844;
                    var r = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                    if (!r) return false;
                    return r.width >= vw * 0.92 && r.height >= vh * 0.85;
                  } catch (_e) { return false; }
                }

                function hasHardHiddenAncestor(el) {
                  var cur = el;
                  while (cur && cur.nodeType === 1) {
                    if (cur.hidden) return true;
                    if (cur.hasAttribute && cur.hasAttribute("inert")) return true;
                    var st = getStyle(cur);
                    if (st && (st.display === "none" || st.visibility === "hidden" || parseFloat(st.opacity || "1") === 0)) {
                      return true;
                    }
                    cur = cur.parentElement;
                  }
                  return false;
                }

                function hasAriaHiddenAncestor(el, hasVerifiedModal) {
                  var cur = el;
                  while (cur && cur.nodeType === 1) {
                    if (cur.getAttribute && cur.getAttribute("aria-hidden") === "true") {
                      // When no genuine modal dialog is open, ignore misapplied aria-hidden on full-viewport
                      // outer layout shells so SPA roots cannot starve the entire page.
                      if (!hasVerifiedModal && cur !== el && isFullViewportShell(cur)) {
                        cur = cur.parentElement;
                        continue;
                      }
                      return true;
                    }
                    cur = cur.parentElement;
                  }
                  return false;
                }

                function isFrameChainVisible(rootEntry) {
                  var cur = rootEntry;
                  while (cur && cur.parentEntry && cur.frameEl) {
                    var fe = cur.frameEl;
                    if (hasHardHiddenAncestor(fe)) return false;
                    var fr = effectiveRect(fe);
                    if (!fr || fr.width < 2 || fr.height < 2) return false;
                    cur = cur.parentEntry;
                  }
                  return true;
                }

                function checkVisibility(el, rootEntry, hasVerifiedModal, ignoreAriaHidden, countDrops) {
                  if (!el || el.nodeType !== 1) return false;
                  var tag = (el.tagName || "").toLowerCase();
                  if (tag === "input" && ((el.getAttribute("type") || "").toLowerCase() === "hidden")) return false;
                  if (hasHardHiddenAncestor(el)) return false;
                  if (!ignoreAriaHidden && hasAriaHiddenAncestor(el, hasVerifiedModal)) {
                    if (countDrops) diag.droppedAriaHidden++;
                    return false;
                  }
                  if (!isFrameChainVisible(rootEntry)) {
                    if (countDrops) diag.droppedZeroRect++;
                    return false;
                  }
                  var rect = effectiveRect(el);
                  if (!rect || rect.width < 1 || rect.height < 1) {
                    if (countDrops) diag.droppedZeroRect++;
                    return false;
                  }
                  return true;
                }

                // 1. Collect all accessible roots: main document, open Shadow DOM roots, and accessible same-origin iframes.
                var roots = [];
                var visitedRoots = [];
                var crossOriginIframes = [];

                function collectRoots(rootNode, docNode, winNode, frameEl, parentEntry, depth, inShadow) {
                  if (!rootNode || visitedRoots.indexOf(rootNode) !== -1 || depth > 8) return;
                  visitedRoots.push(rootNode);
                  var entry = {
                    root: rootNode,
                    doc: docNode,
                    win: winNode,
                    frameEl: frameEl,
                    parentEntry: parentEntry,
                    depth: depth,
                    inShadow: inShadow
                  };
                  roots.push(entry);

                  // Clear previous refs inside this root.
                  try {
                    var oldRefs = rootNode.querySelectorAll ? rootNode.querySelectorAll("[data-kira-ref]") : [];
                    for (var r = 0; r < oldRefs.length; r++) {
                      oldRefs[r].removeAttribute("data-kira-ref");
                    }
                  } catch (_clrErr) {}

                  var allEls = [];
                  try {
                    allEls = rootNode.querySelectorAll ? rootNode.querySelectorAll("*") : [];
                  } catch (_allErr) { allEls = []; }

                  for (var i = 0; i < allEls.length; i++) {
                    var node = allEls[i];
                    if (node.shadowRoot) {
                      diag.shadowRootsTraversed++;
                      collectRoots(node.shadowRoot, docNode, winNode, frameEl, parentEntry, depth, true);
                    }
                    var t = (node.tagName || "").toLowerCase();
                    if (t === "iframe" || t === "frame") {
                      var accessible = false;
                      try {
                        var childDoc = node.contentDocument;
                        var childWin = node.contentWindow;
                        if (childDoc && (childDoc.documentElement || childDoc.body)) {
                          accessible = true;
                          diag.iframesTraversed++;
                          collectRoots(childDoc, childDoc, childWin || winNode, node, entry, depth + 1, false);
                        }
                      } catch (_xErr) {
                        accessible = false;
                      }
                      if (!accessible) {
                        try {
                          var xr = effectiveRect(node);
                          if (xr && xr.width >= 20 && xr.height >= 20 && !hasHardHiddenAncestor(node)) {
                            diag.crossOriginIframes++;
                            crossOriginIframes.push({ el: node, rootEntry: entry });
                          }
                        } catch (_xrErr) {}
                      }
                    }
                  }
                }

                window.__kiraRefMap = Object.create(null);
                collectRoots(document, document, window, null, null, 0, false);

                function hasVisibleInteractiveInside(container, rootEntry) {
                  try {
                    if (container.matches && container.matches(INTERACTIVE_SEL) && checkVisibility(container, rootEntry, false, false, false)) {
                      return true;
                    }
                    var list = container.querySelectorAll ? container.querySelectorAll(INTERACTIVE_SEL) : [];
                    for (var i = 0; i < list.length; i++) {
                      if (checkVisibility(list[i], rootEntry, false, false, false)) return true;
                    }
                  } catch (_e) {}
                  return false;
                }

                function isAppRootShell(el) {
                  var id = (el.id || "").toLowerCase();
                  if (id === "root" || id === "app" || id === "__next" || id === "react-root" || id === "app-root") return true;
                  var tag = (el.tagName || "").toLowerCase();
                  if (tag === "main" || tag === "body" || tag === "html") return true;
                  var role = (el.getAttribute("role") || "").toLowerCase();
                  if (role === "application" || role === "main") return true;
                  return false;
                }

                function findActiveModal() {
                  var best = null;
                  var bestRoot = null;
                  var bestZ = -1;
                  // Primary pass: genuine semantic dialogs across all roots that actually contain visible interactive controls.
                  for (var ri = 0; ri < roots.length; ri++) {
                    var re = roots[ri];
                    var candidates = [];
                    try {
                      candidates = re.root.querySelectorAll ? Array.prototype.slice.call(re.root.querySelectorAll(DIALOG_SEL)) : [];
                    } catch (_e) { candidates = []; }
                    for (var i = 0; i < candidates.length; i++) {
                      var c = candidates[i];
                      if (!checkVisibility(c, re, false, false, false)) continue;
                      var r = effectiveRect(c);
                      if (!r || r.width < 80 || r.height < 60) continue;
                      if (!hasVisibleInteractiveInside(c, re)) continue;
                      var st = getStyle(c);
                      var z = parseInt(st ? st.zIndex : "0", 10);
                      if (isNaN(z)) z = 0;
                      if (!best || z >= bestZ) {
                        best = c;
                        bestRoot = re;
                        bestZ = z;
                      }
                    }
                  }
                  if (best) return { el: best, rootEntry: bestRoot };

                  // Secondary pass: bounded floating portal overlay (NEVER a full-viewport SPA root shell).
                  var bodyChildren = document.body ? document.body.children : [];
                  var vw = window.innerWidth || 390;
                  var vh = window.innerHeight || 844;
                  for (var j = bodyChildren.length - 1; j >= 0; j--) {
                    var child = bodyChildren[j];
                    if (isAppRootShell(child)) continue;
                    if (!checkVisibility(child, roots[0], false, false, false)) continue;
                    var cst = getStyle(child);
                    if (!cst || cst.position !== "fixed") continue;
                    var cz = parseInt(cst.zIndex, 10);
                    if (isNaN(cz) || cz < 20) continue;
                    var cr = effectiveRect(child);
                    if (!cr || cr.width < 120 || cr.height < 80) continue;
                    // Skip full-viewport app shells covering >=96% of both axes unless they explicitly mark dialog role.
                    if (cr.width >= vw * 0.96 && cr.height >= vh * 0.96) continue;
                    if (hasVisibleInteractiveInside(child, roots[0])) {
                      return { el: child, rootEntry: roots[0] };
                    }
                  }
                  return null;
                }

                function isOccludedByModal(el, rootEntry, modalInfo) {
                  if (!modalInfo || !modalInfo.el) return false;
                  if (modalInfo.el === el || (modalInfo.el.contains && modalInfo.el.contains(el))) return false;
                  // Cross-document occlusion: if element lives in an iframe, test whether the modal sits in the same
                  // document or covers the host iframe in the modal's document.
                  var testEl = el;
                  var testRoot = rootEntry.root;
                  var testWin = rootEntry.win || window;
                  if (rootEntry.doc !== modalInfo.rootEntry.doc) {
                    // Walk up to the host frame inside modalInfo's document if any.
                    var cur = rootEntry;
                    while (cur && cur.parentEntry && cur.parentEntry.doc !== modalInfo.rootEntry.doc) {
                      cur = cur.parentEntry;
                    }
                    if (cur && cur.frameEl && cur.parentEntry && cur.parentEntry.doc === modalInfo.rootEntry.doc) {
                      testEl = cur.frameEl;
                      testRoot = cur.parentEntry.root;
                      testWin = cur.parentEntry.win || window;
                    } else {
                      return false;
                    }
                  }
                  var hitOwner = (testRoot && typeof testRoot.elementFromPoint === "function")
                    ? testRoot
                    : (testEl.ownerDocument || document);
                  if (!hitOwner || typeof hitOwner.elementFromPoint !== "function") return false;
                  var rect = effectiveRect(testEl);
                  if (!rect) return true;
                  var vw = testWin.innerWidth || 390;
                  var vh = testWin.innerHeight || 844;
                  if (rect.bottom < 0 || rect.top > vh || rect.right < 0 || rect.left > vw) return false;
                  var cx = Math.max(1, Math.min(vw - 1, rect.left + rect.width / 2));
                  var cy = Math.max(1, Math.min(vh - 1, rect.top + rect.height / 2));
                  var topEl = hitOwner.elementFromPoint(cx, cy);
                  if (!topEl) return false;
                  if (topEl === testEl || testEl.contains(topEl) || topEl.contains(testEl)) return false;
                  // Only count as modal-occluded if the hit element is inside the active modal or its backdrop sibling.
                  return !!(modalInfo.el.contains && modalInfo.el.contains(topEl)) ||
                    (getStyle(topEl) && getStyle(topEl).position === "fixed");
                }

                function labelFor(el, doc) {
                  var aria = el.getAttribute("aria-label");
                  if (aria && aria.trim()) return clean(aria, 90);
                  var labelledBy = el.getAttribute("aria-labelledby");
                  if (labelledBy && doc && doc.getElementById) {
                    var parts = labelledBy.trim().split(/\s+/).map(function(id){
                      var n = doc.getElementById(id);
                      return n ? (n.innerText || n.textContent || "") : "";
                    }).join(" ");
                    if (parts.trim()) return clean(parts, 90);
                  }
                  if (el.id && doc && doc.querySelector) {
                    try {
                      var w = winOf(el);
                      var escapedId = (w && w.CSS && typeof w.CSS.escape === "function")
                        ? w.CSS.escape(el.id)
                        : el.id.replace(/["\\]/g, "\\$&");
                      var lbl = doc.querySelector('label[for="' + escapedId + '"]');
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

                // 2. Scope resolution: accurate querySelectorAll(SCOPE_SEL) across ALL roots with zero silent fallback!
                var selectorMatched = null;
                var matchedRootsCount = null;
                var scopeMatches = [];
                if (SCOPE_SEL) {
                  for (var sr = 0; sr < roots.length; sr++) {
                    var rEntry = roots[sr];
                    try {
                      var hits = rEntry.root.querySelectorAll ? rEntry.root.querySelectorAll(SCOPE_SEL) : [];
                      for (var h = 0; h < hits.length; h++) {
                        scopeMatches.push({ container: hits[h], rootEntry: rEntry });
                      }
                    } catch (_selErr) {}
                  }
                  matchedRootsCount = scopeMatches.length;
                  selectorMatched = matchedRootsCount > 0;
                }

                var modalInfo = SCOPE_SEL ? null : findActiveModal();
                var activeModal = modalInfo ? modalInfo.el : null;
                var activeModalTitle = null;
                if (activeModal) {
                  var headingEl = activeModal.querySelector ? activeModal.querySelector("h1,h2,h3,[role='heading']") : null;
                  var rawTitle = activeModal.getAttribute("aria-label") || (headingEl ? (headingEl.innerText || headingEl.textContent || "") : "");
                  activeModalTitle = clean(rawTitle, 80) || null;
                }

                // 3. Collect ordered interactive candidates across scoped containers or all roots.
                var orderedEntries = [];
                var seenEls = [];
                function pushCandidate(el, rootEntry) {
                  if (!el || seenEls.indexOf(el) !== -1) return;
                  seenEls.push(el);
                  orderedEntries.push({ el: el, rootEntry: rootEntry });
                }

                if (SCOPE_SEL) {
                  if (selectorMatched) {
                    for (var sm = 0; sm < scopeMatches.length; sm++) {
                      var sc = scopeMatches[sm];
                      try {
                        if (sc.container.matches && sc.container.matches(INTERACTIVE_SEL)) {
                          pushCandidate(sc.container, sc.rootEntry);
                        }
                        var inner = sc.container.querySelectorAll ? sc.container.querySelectorAll(INTERACTIVE_SEL) : [];
                        for (var ii = 0; ii < inner.length; ii++) {
                          pushCandidate(inner[ii], sc.rootEntry);
                        }
                      } catch (_scErr) {}
                    }
                  }
                } else {
                  if (activeModal) {
                    try {
                      var modalNodes = activeModal.querySelectorAll ? activeModal.querySelectorAll(INTERACTIVE_SEL) : [];
                      for (var mn = 0; mn < modalNodes.length; mn++) {
                        pushCandidate(modalNodes[mn], modalInfo.rootEntry);
                      }
                    } catch (_mnErr) {}
                  }
                  for (var ar = 0; ar < roots.length; ar++) {
                    var re2 = roots[ar];
                    try {
                      var nodes = re2.root.querySelectorAll ? re2.root.querySelectorAll(INTERACTIVE_SEL) : [];
                      for (var ni = 0; ni < nodes.length; ni++) {
                        pushCandidate(nodes[ni], re2);
                      }
                    } catch (_niErr) {}
                  }
                }

                diag.rawCandidates = orderedEntries.length;

                var hasPasswordField = false;
                var hasPaymentField = false;
                for (var pf = 0; pf < roots.length; pf++) {
                  try {
                    if (roots[pf].root.querySelector && roots[pf].root.querySelector('iframe[src*="stripe"],iframe[src*="braintree"],iframe[src*="paypal"],iframe[src*="adyen"],iframe[src*="checkout"]')) {
                      hasPaymentField = true;
                      break;
                    }
                  } catch (_pfErr) {}
                }

                function collectVisibleMatches(ignoreAriaHidden, countDrops) {
                  var out = [];
                  for (var i = 0; i < orderedEntries.length; i++) {
                    var rec = orderedEntries[i];
                    var el = rec.el;
                    var re = rec.rootEntry;
                    if (!checkVisibility(el, re, !!activeModal, ignoreAriaHidden, countDrops)) continue;
                    if (activeModal && isOccludedByModal(el, re, modalInfo)) {
                      if (countDrops) diag.droppedOccluded++;
                      continue;
                    }
                    var tag = (el.tagName || "").toLowerCase();
                    var inputType = tag === "input" ? ((el.getAttribute("type") || "text").toLowerCase()) : (tag === "button" ? ((el.getAttribute("type") || "").toLowerCase() || null) : null);
                    var auto = (el.getAttribute("autocomplete") || "").toLowerCase();
                    var testId = el.getAttribute("data-testid");
                    var metaText = [el.getAttribute("name") || "", el.id || "", el.getAttribute("placeholder") || "", el.getAttribute("aria-label") || "", testId || ""].join(" ");
                    var isPwd = inputType === "password" || /(current|new)-password/i.test(auto);
                    var isPay = /(^|\s)cc-[a-z-]+/i.test(auto) || PAY_HINT.test(metaText);
                    if (isPwd) hasPasswordField = true;
                    if (isPay) hasPaymentField = true;

                    var label = labelFor(el, re.doc);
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

                    out.push({
                      el: el,
                      rootEntry: re,
                      tag: tag,
                      inputType: inputType,
                      label: label,
                      role: role,
                      testId: testId ? clean(testId, 50) : null,
                      sensitive: sensitive,
                      valuePreview: valuePreview,
                      inModal: !!(activeModal && activeModal.contains && activeModal.contains(el))
                    });
                  }
                  return out;
                }

                var matchedNodes = collectVisibleMatches(false, true);
                if (matchedNodes.length === 0 && diag.droppedAriaHidden > 0 && !activeModal) {
                  // Resilience pass: if every candidate on the page was hidden solely by an outer aria-hidden="true",
                  // recover them cleanly instead of returning an empty page.
                  diag.ariaHiddenFallbackUsed = true;
                  matchedNodes = collectVisibleMatches(true, false);
                }

                // Append visible cross-origin iframe landmarks when not explicitly selector-scoped.
                if (!SCOPE_SEL && crossOriginIframes.length > 0) {
                  for (var ci = 0; ci < crossOriginIframes.length; ci++) {
                    var xEntry = crossOriginIframes[ci];
                    var xEl = xEntry.el;
                    var srcAttr = xEl.getAttribute("src") || "";
                    var hostLabel = "";
                    try { if (srcAttr) hostLabel = new URL(srcAttr, window.location.href).hostname; } catch (_uErr) {}
                    var frameLabel = clean(xEl.getAttribute("title") || xEl.getAttribute("aria-label") || hostLabel || "Embedded cross-origin frame", 90);
                    if (QUERY && (frameLabel.toLowerCase().indexOf(QUERY) === -1 && "iframe".indexOf(QUERY) === -1)) continue;
                    matchedNodes.push({
                      el: xEl,
                      rootEntry: xEntry.rootEntry,
                      tag: "iframe",
                      inputType: null,
                      label: frameLabel,
                      role: "iframe",
                      testId: xEl.getAttribute("data-testid") ? clean(xEl.getAttribute("data-testid"), 50) : null,
                      sensitive: false,
                      valuePreview: hostLabel || null,
                      inModal: !!(activeModal && activeModal.contains && activeModal.contains(xEl))
                    });
                  }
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
                  window.__kiraRefMap[ref] = el2;
                  try { el2.setAttribute("data-kira-ref", ref); } catch (_refErr) {}

                  var checked = null;
                  if (m.inputType === "checkbox" || m.inputType === "radio") {
                    checked = !!el2.checked;
                  } else if (el2.hasAttribute && el2.hasAttribute("aria-checked")) {
                    checked = el2.getAttribute("aria-checked") === "true";
                  }
                  var expanded = (el2.hasAttribute && el2.hasAttribute("aria-expanded")) ? (el2.getAttribute("aria-expanded") === "true") : null;
                  var irrev = isPostFormSubmit(el2, m.tag, m.inputType || "") || EN_IRREV.test(m.label) || AR_IRREV.test(m.label) || (m.testId && /tweetButton|postButton|submit/i.test(m.testId));

                  elements.push({
                    ref: ref,
                    role: m.role,
                    tag: m.tag,
                    label: m.label,
                    inputType: m.inputType,
                    valuePreview: m.valuePreview,
                    disabled: !!el2.disabled || (el2.getAttribute && el2.getAttribute("aria-disabled") === "true"),
                    checked: checked,
                    sensitive: m.sensitive,
                    irreversibleHint: !!irrev,
                    testId: m.testId,
                    expanded: expanded,
                    inModal: m.inModal,
                    frameDepth: m.rootEntry.depth,
                    inShadowDom: m.rootEntry.inShadow
                  });
                }

                // 4. Visible text extraction across scoped matches, active modal, main document,
                // open Shadow DOM trees (e.g. X Chat `dm-message-scroller`), and accessible same-origin iframes.
                function collectShadowTexts(rootNode, budget, outParts, seenSet) {
                  if (!rootNode || budget <= 0) return;
                  try {
                    var els = rootNode.querySelectorAll ? rootNode.querySelectorAll("*") : [];
                    for (var i = 0; i < els.length; i++) {
                      var sr = els[i].shadowRoot;
                      if (!sr || seenSet.indexOf(sr) !== -1) continue;
                      seenSet.push(sr);
                      var st = clean(sr.innerText || sr.textContent || "", budget);
                      if (st && outParts.indexOf(st) === -1) {
                        outParts.push(st);
                        budget -= st.length;
                      }
                      if (budget > 0) collectShadowTexts(sr, budget, outParts, seenSet);
                      if (budget <= 0) break;
                    }
                  } catch (_shErr) {}
                }

                function extractNodeText(node, limit) {
                  if (!node) return "";
                  var parts = [];
                  var primary = clean(node.innerText || node.textContent || "", limit);
                  if (primary) parts.push(primary);
                  var remaining = limit - primary.length;
                  if (remaining > 80) {
                    collectShadowTexts(node, remaining, parts, []);
                  }
                  return clean(parts.join(" | "), limit);
                }

                var visibleText = "";
                if (SCOPE_SEL) {
                  if (selectorMatched) {
                    var scopeTexts = [];
                    for (var stIdx = 0; stIdx < scopeMatches.length && scopeTexts.join(" | ").length < MAX_TEXT; stIdx++) {
                      var stTxt = extractNodeText(scopeMatches[stIdx].container, MAX_TEXT);
                      if (stTxt && scopeTexts.indexOf(stTxt) === -1) scopeTexts.push(stTxt);
                    }
                    visibleText = clean(scopeTexts.join(" | "), MAX_TEXT);
                  }
                } else {
                  var textParts = [];
                  if (activeModal) {
                    var modalTxt = extractNodeText(activeModal, MAX_TEXT);
                    if (modalTxt) textParts.push(modalTxt);
                  }
                  var bodyTxt = document.body ? extractNodeText(document.body, MAX_TEXT) : "";
                  if (bodyTxt && textParts.indexOf(bodyTxt) === -1) {
                    if (!activeModal || (textParts.length === 0) || textParts[0].length < MAX_TEXT / 2) {
                      textParts.push(bodyTxt);
                    }
                  }
                  // Append text from open shadow roots and accessible same-origin iframes when room remains.
                  for (var frIdx = 1; frIdx < roots.length && textParts.join(" | ").length < MAX_TEXT; frIdx++) {
                    var frEntry = roots[frIdx];
                    var room = Math.max(300, MAX_TEXT - textParts.join(" | ").length);
                    if (frEntry.inShadow && frEntry.root) {
                      var shTxt = clean(frEntry.root.innerText || frEntry.root.textContent || "", room);
                      if (shTxt && textParts.indexOf(shTxt) === -1 && textParts.join(" ").indexOf(shTxt) === -1) {
                        textParts.push(shTxt);
                      }
                    } else if (frEntry.depth > 0 && !frEntry.inShadow && frEntry.doc && frEntry.doc.body) {
                      var fTxt = extractNodeText(frEntry.doc.body, room);
                      if (fTxt && textParts.indexOf(fTxt) === -1) textParts.push(fTxt);
                    }
                  }
                  visibleText = clean(textParts.join(" | "), MAX_TEXT);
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
                  batchIndex: batchIndex,
                  selectorMatched: selectorMatched,
                  matchedRoots: matchedRootsCount,
                  diagnostics: diag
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
                    $RESOLVE_REF_JS
                    var el = resolveKiraRef($ref);
                    if (!el) return JSON.stringify({ ok: false, error: "ref_not_found" });
                    var doc = el.ownerDocument || document;
                    var win = doc.defaultView || window;
                    if (el.scrollIntoView) el.scrollIntoView({ block: "center", inline: "nearest" });
                    if (el.focus) el.focus();
                    try {
                      var PE = win.PointerEvent || PointerEvent;
                      var ME = win.MouseEvent || MouseEvent;
                      el.dispatchEvent(new PE("pointerdown", { bubbles: true, cancelable: true }));
                      el.dispatchEvent(new ME("mousedown", { bubbles: true, cancelable: true }));
                      el.dispatchEvent(new PE("pointerup", { bubbles: true, cancelable: true }));
                      el.dispatchEvent(new ME("mouseup", { bubbles: true, cancelable: true }));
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
                    $RESOLVE_REF_JS
                    var el = resolveKiraRef($ref);
                    if (!el) return JSON.stringify({ ok: false, error: "ref_not_found" });
                    var doc = el.ownerDocument || document;
                    var win = doc.defaultView || window;
                    var type = (el.getAttribute("type") || "").toLowerCase();
                    var auto = (el.getAttribute("autocomplete") || "").toLowerCase();
                    if (type === "password" || /(^|\s)(cc-[a-z-]+|current-password|new-password|one-time-code)(\s|$)/i.test(auto)) {
                      return JSON.stringify({ ok: false, error: "sensitive_field_blocked" });
                    }
                    if (el.scrollIntoView) el.scrollIntoView({ block: "center", inline: "nearest" });
                    if (el.focus) el.focus();
                    var val = $text;
                    var ce = el.getAttribute("contenteditable");
                    var Ev = win.Event || Event;
                    var IEv = win.InputEvent || InputEvent;
                    var KEv = win.KeyboardEvent || KeyboardEvent;
                    if (ce === "true" || ce === "" || el.isContentEditable) {
                      function normCe(s) {
                        return String(s || "").replace(/\r\n/g, "\n").replace(/\u200B/g, "").trim();
                      }
                      var expectedNorm = normCe(val);
                      var sel = win.getSelection ? win.getSelection() : window.getSelection();
                      function selectAllEl() {
                        try {
                          var range = doc.createRange();
                          range.selectNodeContents(el);
                          sel.removeAllRanges();
                          sel.addRange(range);
                        } catch (_selErr) {}
                      }
                      function collapseEndEl() {
                        try {
                          var range = doc.createRange();
                          range.selectNodeContents(el);
                          range.collapse(false);
                          sel.removeAllRanges();
                          sel.addRange(range);
                        } catch (_colErr) {}
                      }
                      // Replace any existing editor content cleanly first without firing duplicate beforeinput events
                      // (double-firing synthetic beforeinput + execCommand causes Draft.js/Lexical to miscompute
                      // RTL UTF-16 selection offsets and truncate the final Arabic character).
                      if (normCe(el.innerText || el.textContent || "").length > 0) {
                        selectAllEl();
                        try { doc.execCommand("delete", false, null); } catch (_delErr) {}
                      }
                      selectAllEl();
                      var inserted = false;
                      try {
                        inserted = doc.execCommand("insertText", false, val);
                      } catch (_ecErr) {}
                      var observedNorm = normCe(el.innerText || el.textContent || "");
                      // Reconcile dropped trailing characters (e.g. final Arabic glyph clipped by Draft.js/Lexical).
                      if (observedNorm.length > 0 && observedNorm.length < expectedNorm.length && expectedNorm.indexOf(observedNorm) === 0) {
                        var missingSuffix = expectedNorm.slice(observedNorm.length);
                        collapseEndEl();
                        try {
                          doc.execCommand("insertText", false, missingSuffix);
                        } catch (_sufErr) {}
                        observedNorm = normCe(el.innerText || el.textContent || "");
                      }
                      if (!inserted || observedNorm !== expectedNorm) {
                        // Try a single clean DataTransfer paste event for React/Lexical editors before direct textContent fallback.
                        var pasted = false;
                        try {
                          var CE = win.ClipboardEvent || ClipboardEvent;
                          var DT = win.DataTransfer || DataTransfer;
                          if (CE && DT) {
                            selectAllEl();
                            var dt = new DT();
                            dt.setData("text/plain", val);
                            el.dispatchEvent(new CE("paste", { clipboardData: dt, bubbles: true, cancelable: true }));
                            observedNorm = normCe(el.innerText || el.textContent || "");
                            pasted = observedNorm === expectedNorm;
                          }
                        } catch (_pasteErr) {}
                        if (!pasted && observedNorm !== expectedNorm) {
                          el.textContent = val;
                          collapseEndEl();
                          try {
                            el.dispatchEvent(new IEv("input", { inputType: "insertText", data: val, bubbles: true }));
                          } catch (_ieErr) {
                            el.dispatchEvent(new Ev("input", { bubbles: true }));
                          }
                        }
                      }
                      collapseEndEl();
                    } else {
                      var proto = el.tagName === "TEXTAREA" ? (win.HTMLTextAreaElement || HTMLTextAreaElement).prototype : (win.HTMLInputElement || HTMLInputElement).prototype;
                      var setter = Object.getOwnPropertyDescriptor(proto, "value");
                      if (setter && setter.set) setter.set.call(el, val); else el.value = val;
                      el.dispatchEvent(new Ev("input", { bubbles: true }));
                    }
                    el.dispatchEvent(new Ev("change", { bubbles: true }));
                    if ($submit) {
                      el.dispatchEvent(new KEv("keydown", { key: "Enter", code: "Enter", keyCode: 13, bubbles: true }));
                      el.dispatchEvent(new KEv("keyup", { key: "Enter", code: "Enter", keyCode: 13, bubbles: true }));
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
                    $RESOLVE_REF_JS
                    var el = resolveKiraRef($ref);
                    if (!el || (el.tagName || "").toLowerCase() !== "select") {
                      return JSON.stringify({ ok: false, error: "select_ref_not_found" });
                    }
                    var doc = el.ownerDocument || document;
                    var win = doc.defaultView || window;
                    var Ev = win.Event || Event;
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
                    el.dispatchEvent(new Ev("input", { bubbles: true }));
                    el.dispatchEvent(new Ev("change", { bubbles: true }));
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
                    $RESOLVE_REF_JS
                    var el = resolveKiraRef($ref);
                    if (!el) return JSON.stringify({ ok: false, error: "ref_not_found" });
                    var doc = el.ownerDocument || document;
                    var win = doc.defaultView || window;
                    var KEv = win.KeyboardEvent || KeyboardEvent;
                    if (el.focus) el.focus();
                    el.dispatchEvent(new KEv("keydown", { key: "Enter", code: "Enter", keyCode: 13, bubbles: true, cancelable: true }));
                    el.dispatchEvent(new KEv("keypress", { key: "Enter", code: "Enter", keyCode: 13, bubbles: true, cancelable: true }));
                    el.dispatchEvent(new KEv("keyup", { key: "Enter", code: "Enter", keyCode: 13, bubbles: true }));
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
                    $RESOLVE_REF_JS
                    var refId = $ref;
                    var el = refId ? resolveKiraRef(refId) : (document.activeElement || document.body);
                    if (refId && !el) return JSON.stringify({ ok: false, error: "ref_not_found" });
                    var doc = (el && el.ownerDocument) || document;
                    var win = doc.defaultView || window;
                    var KEv = win.KeyboardEvent || KeyboardEvent;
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
                    var target = el || doc.body;
                    target.dispatchEvent(new KEv("keydown", opts));
                    target.dispatchEvent(new KEv("keypress", opts));
                    target.dispatchEvent(new KEv("keyup", opts));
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
                    $RESOLVE_REF_JS
                    var el = resolveKiraRef($ref);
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
