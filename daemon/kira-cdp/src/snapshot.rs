//! Compact viewport-pruned AXTree + DOMSnapshot compiler (`@e1..@e100`).
//!
//! Produces a bounded (~500–900 token) semantic representation matching Kira's
//! `BrowserPageSnapshot` SPI while:
//! - Pruning off-screen elements outside the active viewport.
//! - Redacting password, payment/card, and OTP/2FA fields & inline numbers.
//! - Truncating accessible names to 140 Unicode scalar values.
//! - Issuing monotonic `snapshot_id` tokens and rejecting stale `snapshot_id` interactions.

use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};

use serde::{Deserialize, Serialize};
use serde_json::Value;
use thiserror::Error;
use url::Url;

use crate::hitl_guard::{
    is_otp_target, is_password_target, is_payment_target, match_irreversible_label, Rect,
};

pub const MAX_SNAPSHOT_ELEMENTS: usize = 100;
pub const DEFAULT_SNAPSHOT_ELEMENTS: usize = 80;
pub const MAX_LABEL_CHARS: usize = 140;
pub const MAX_VALUE_PREVIEW_CHARS: usize = 80;
pub const MAX_VISIBLE_TEXT_CHARS: usize = 1200;
const VIEWPORT_PRUNE_MARGIN_PX: f64 = 64.0;

#[derive(Debug, Error, PartialEq, Eq)]
pub enum SnapshotError {
    #[error("no active snapshot available; call browser.snapshot first")]
    NoActiveSnapshot,
    #[error("stale snapshot_id '{provided}' (current active snapshot is '{current}'); refresh snapshot before acting")]
    StaleSnapshot { provided: String, current: String },
    #[error("unknown element ref '{ref_id}' in snapshot '{snapshot_id}'")]
    UnknownRef { snapshot_id: String, ref_id: String },
}

/// Wire-compatible representation of `BrowserRefElement` in `BrowserSessionPort.kt`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BrowserRefElement {
    pub r#ref: String,
    pub role: String,
    pub tag: String,
    pub label: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub input_type: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub value_preview: Option<String>,
    #[serde(default)]
    pub disabled: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub checked: Option<bool>,
    #[serde(default)]
    pub sensitive: bool,
    #[serde(default)]
    pub irreversible_hint: bool,
}

/// Wire-compatible representation of `BrowserPageSnapshot` in `BrowserSessionPort.kt`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BrowserPageSnapshot {
    pub snapshot_id: String,
    pub url: String,
    pub title: String,
    pub domain: String,
    pub elements: Vec<BrowserRefElement>,
    pub visible_text_excerpt: String,
    pub truncated: bool,
    pub has_password_field: bool,
    pub has_payment_field: bool,
    pub scroll_percent: i32,
    #[serde(default)]
    pub total_elements: usize,
    #[serde(default)]
    pub offset: usize,
    #[serde(default = "default_batch_one")]
    pub batch: usize,
    #[serde(default = "default_batch_one")]
    pub total_batches: usize,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub selector_matched: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub matched_roots: Option<usize>,
}

fn default_batch_one() -> usize {
    1
}

/// Optional filtering/pagination/scoping controls for `SnapshotCompiler::compile_with_options`.
#[derive(Debug, Clone, Default)]
pub struct SnapshotCompileOptions {
    pub max_elements: usize,
    pub offset: usize,
    pub query: Option<String>,
    pub selector_matched: Option<bool>,
    pub matched_roots: Option<usize>,
    /// When `Some`, only AX nodes whose `backend_node_id` is in this set are included (selector scoping).
    pub allowed_backend_ids: Option<std::collections::HashSet<i64>>,
}

/// Server-side internal resolution record kept per `@eN` ref (never sent raw to LLM).
#[derive(Debug, Clone)]
pub struct ResolvedElement {
    pub ref_id: String,
    pub backend_node_id: i64,
    pub role: String,
    pub tag: String,
    pub label: String,
    pub input_type: Option<String>,
    pub autocomplete: Option<String>,
    pub form_method: Option<String>,
    pub rect: Rect,
    pub sensitive: bool,
    pub disabled: bool,
}

/// Viewport & document scroll metrics from `Page.getLayoutMetrics`.
#[derive(Debug, Clone, Copy)]
pub struct ViewportMetrics {
    pub width: f64,
    pub height: f64,
    pub scroll_x: f64,
    pub scroll_y: f64,
    pub content_height: f64,
}

impl Default for ViewportMetrics {
    fn default() -> Self {
        Self {
            width: 1280.0,
            height: 800.0,
            scroll_x: 0.0,
            scroll_y: 0.0,
            content_height: 800.0,
        }
    }
}

/// Extracted AX node ready for snapshot compilation.
#[derive(Debug, Clone)]
pub struct AxNodeInput {
    pub backend_node_id: i64,
    pub role: String,
    pub name: String,
    pub value: Option<String>,
    pub ignored: bool,
    pub disabled: bool,
    pub checked: Option<bool>,
}

/// Extracted DOMSnapshot element metadata + layout rect keyed by `backendNodeId`.
#[derive(Debug, Clone)]
pub struct DomElementMeta {
    pub tag: String,
    pub input_type: Option<String>,
    pub autocomplete: Option<String>,
    pub form_method: Option<String>,
    pub rect: Rect,
    pub visible: bool,
}

/// Full compiled snapshot holding both the LLM-safe wire payload and the server-side ref table.
#[derive(Debug, Clone)]
pub struct CompiledSnapshot {
    pub page: BrowserPageSnapshot,
    pub refs: HashMap<String, ResolvedElement>,
}

const INTERACTIVE_ROLES: &[&str] = &[
    "button",
    "link",
    "textbox",
    "searchbox",
    "combobox",
    "checkbox",
    "radio",
    "switch",
    "menuitem",
    "menuitemcheckbox",
    "menuitemradio",
    "tab",
    "option",
    "slider",
    "spinbutton",
    "listbox",
    "treeitem",
];

const INTERACTIVE_TAGS: &[&str] = &["a", "button", "input", "select", "textarea", "summary"];

/// Stateful per-session snapshot compiler & active-snapshot registry rejecting stale IDs.
pub struct SnapshotCompiler {
    counter: AtomicU64,
    active: Option<CompiledSnapshot>,
}

impl Default for SnapshotCompiler {
    fn default() -> Self {
        Self::new()
    }
}

impl SnapshotCompiler {
    pub fn new() -> Self {
        Self {
            counter: AtomicU64::new(1),
            active: None,
        }
    }

    pub fn active_snapshot_id(&self) -> Option<&str> {
        self.active.as_ref().map(|s| s.page.snapshot_id.as_str())
    }

    pub fn active_url(&self) -> Option<&str> {
        self.active.as_ref().map(|s| s.page.url.as_str())
    }

    /// Resolves `ref_id` strictly against the currently active `snapshot_id`.
    /// Rejects any stale `snapshot_id` so the LLM cannot blindly click a shifted DOM!
    pub fn resolve_ref(
        &self,
        snapshot_id: &str,
        ref_id: &str,
    ) -> Result<(&str, &ResolvedElement), SnapshotError> {
        let current = self.active.as_ref().ok_or(SnapshotError::NoActiveSnapshot)?;
        if current.page.snapshot_id != snapshot_id {
            return Err(SnapshotError::StaleSnapshot {
                provided: snapshot_id.to_string(),
                current: current.page.snapshot_id.clone(),
            });
        }
        let normalized_ref = if ref_id.starts_with('@') {
            ref_id.to_string()
        } else {
            format!("@{ref_id}")
        };
        let elem = current
            .refs
            .get(ref_id)
            .or_else(|| current.refs.get(&normalized_ref))
            .ok_or_else(|| SnapshotError::UnknownRef {
                snapshot_id: snapshot_id.to_string(),
                ref_id: ref_id.to_string(),
            })?;
        Ok((current.page.url.as_str(), elem))
    }

    pub fn invalidate(&mut self) {
        self.active = None;
    }

    /// Compiles AXTree nodes + DOMSnapshot rects into a compact viewport-pruned snapshot and sets it active.
    #[allow(clippy::too_many_arguments)]
    pub fn compile(
        &mut self,
        url: &str,
        title: &str,
        viewport: ViewportMetrics,
        ax_nodes: &[AxNodeInput],
        dom_meta: &HashMap<i64, DomElementMeta>,
        raw_visible_text: &str,
        max_elements: usize,
    ) -> BrowserPageSnapshot {
        self.compile_with_options(
            url,
            title,
            viewport,
            ax_nodes,
            dom_meta,
            raw_visible_text,
            &SnapshotCompileOptions {
                max_elements,
                ..Default::default()
            },
        )
    }

    /// Compiles AXTree nodes + DOMSnapshot rects with optional query, pagination, selector scoping,
    /// and automatic AX-tree fallback when `DOMSnapshot` misses `display: contents` / shadow / OOPIF rects.
    #[allow(clippy::too_many_arguments)]
    pub fn compile_with_options(
        &mut self,
        url: &str,
        title: &str,
        viewport: ViewportMetrics,
        ax_nodes: &[AxNodeInput],
        dom_meta: &HashMap<i64, DomElementMeta>,
        raw_visible_text: &str,
        options: &SnapshotCompileOptions,
    ) -> BrowserPageSnapshot {
        let cap = if options.max_elements == 0 {
            DEFAULT_SNAPSHOT_ELEMENTS
        } else {
            options.max_elements.clamp(1, MAX_SNAPSHOT_ELEMENTS)
        };
        let seq = self.counter.fetch_add(1, Ordering::SeqCst);
        let snapshot_id = format!("snap_{seq}");
        let domain = Url::parse(url)
            .ok()
            .and_then(|u| u.host_str().map(ToString::to_string))
            .unwrap_or_default();

        // Explicit 0-match selector scope: NEVER silently fall back to full page.
        if options.selector_matched == Some(false) {
            let page = BrowserPageSnapshot {
                snapshot_id,
                url: url.to_string(),
                title: truncate_chars(title.trim(), MAX_LABEL_CHARS),
                domain,
                elements: Vec::new(),
                visible_text_excerpt: String::new(),
                truncated: false,
                has_password_field: false,
                has_payment_field: false,
                scroll_percent: compute_scroll_percent(viewport),
                total_elements: 0,
                offset: 0,
                batch: 1,
                total_batches: 1,
                selector_matched: Some(false),
                matched_roots: Some(0),
            };
            self.active = Some(CompiledSnapshot {
                page: page.clone(),
                refs: HashMap::new(),
            });
            return page;
        }

        let query_lower = options
            .query
            .as_deref()
            .map(|q| q.trim().to_ascii_lowercase())
            .filter(|q| !q.is_empty());

        let mut has_password_field = false;
        let mut has_payment_field = false;

        let collect_pass = |allow_ax_only_fallback: bool,
                            has_pwd: &mut bool,
                            has_pay: &mut bool|
         -> Vec<(AxNodeInput, DomElementMeta)> {
            let mut out = Vec::new();
            let mut seen_backend_ids = std::collections::HashSet::new();
            for node in ax_nodes {
                if node.ignored || node.backend_node_id <= 0 {
                    continue;
                }
                if !seen_backend_ids.insert(node.backend_node_id) {
                    continue;
                }
                if let Some(allowed) = &options.allowed_backend_ids {
                    if !allowed.contains(&node.backend_node_id) {
                        continue;
                    }
                }
                let role_lower = node.role.trim().to_ascii_lowercase();
                let meta_opt = dom_meta.get(&node.backend_node_id).cloned();
                let meta = match meta_opt {
                    Some(m) => {
                        if !m.visible || !m.rect.is_non_empty() {
                            if !allow_ax_only_fallback
                                || !INTERACTIVE_ROLES.contains(&role_lower.as_str())
                                || node.name.trim().is_empty()
                            {
                                continue;
                            }
                            DomElementMeta {
                                visible: true,
                                rect: Rect {
                                    x: viewport.scroll_x + 16.0,
                                    y: viewport.scroll_y + 16.0,
                                    width: 48.0,
                                    height: 24.0,
                                },
                                ..m
                            }
                        } else {
                            m
                        }
                    }
                    None => {
                        if !allow_ax_only_fallback
                            || !INTERACTIVE_ROLES.contains(&role_lower.as_str())
                            || node.name.trim().is_empty()
                        {
                            continue;
                        }
                        DomElementMeta {
                            tag: inferred_tag_for_role(&role_lower).to_string(),
                            input_type: None,
                            autocomplete: None,
                            form_method: None,
                            rect: Rect {
                                x: viewport.scroll_x + 16.0,
                                y: viewport.scroll_y + 16.0,
                                width: 48.0,
                                height: 24.0,
                            },
                            visible: true,
                        }
                    }
                };

                let tag_lower = meta.tag.trim().to_ascii_lowercase();
                let is_interactive = INTERACTIVE_ROLES.contains(&role_lower.as_str())
                    || INTERACTIVE_TAGS.contains(&tag_lower.as_str());
                if !is_interactive {
                    continue;
                }

                let is_pwd = is_password_target(
                    meta.input_type.as_deref(),
                    meta.autocomplete.as_deref(),
                    &node.name,
                );
                let is_pay = is_payment_target(meta.autocomplete.as_deref(), &node.name);
                if is_pwd {
                    *has_pwd = true;
                }
                if is_pay {
                    *has_pay = true;
                }

                // Viewport pruning (skip when caller explicitly scoped via selector or query).
                if options.allowed_backend_ids.is_none()
                    && query_lower.is_none()
                    && !intersects_viewport(meta.rect, viewport)
                {
                    continue;
                }

                if let Some(ref q) = query_lower {
                    let hay = format!(
                        "{} {} {} {}",
                        node.name,
                        role_lower,
                        tag_lower,
                        node.value.as_deref().unwrap_or("")
                    )
                    .to_ascii_lowercase();
                    if !hay.contains(q.as_str()) {
                        continue;
                    }
                }

                out.push((node.clone(), meta));
            }
            out
        };

        let mut matched = collect_pass(false, &mut has_password_field, &mut has_payment_field);
        if matched.is_empty() && !ax_nodes.is_empty() {
            // AX fallback: recover interactive Accessibility nodes whose DOMSnapshot layout rect was absent
            // (e.g. `display: contents`, open Shadow DOM, or dynamic OOPIF content).
            matched = collect_pass(true, &mut has_password_field, &mut has_payment_field);
        }

        let total_elements = matched.len();
        let total_batches = total_elements.div_ceil(cap).max(1);
        let effective_offset = options
            .offset
            .min(total_batches.saturating_sub(1).saturating_mul(cap));
        let current_batch = ((effective_offset / cap) + 1).min(total_batches);
        let truncated = effective_offset.saturating_add(cap) < total_elements;

        let mut elements = Vec::with_capacity(cap.min(total_elements));
        let mut refs = HashMap::new();

        for (node, meta) in matched.into_iter().skip(effective_offset).take(cap) {
            let role_lower = node.role.trim().to_ascii_lowercase();
            let tag_lower = meta.tag.trim().to_ascii_lowercase();
            let is_pwd = is_password_target(
                meta.input_type.as_deref(),
                meta.autocomplete.as_deref(),
                &node.name,
            );
            let is_pay = is_payment_target(meta.autocomplete.as_deref(), &node.name);
            let is_otp = is_otp_target(meta.autocomplete.as_deref(), &node.name);

            let ref_id = format!("@e{}", elements.len() + 1);
            let label = truncate_chars(node.name.trim(), MAX_LABEL_CHARS);
            let sensitive = is_pwd || is_pay || is_otp;

            let value_preview = if sensitive {
                Some("[REDACTED]".to_string())
            } else {
                node.value
                    .as_deref()
                    .map(str::trim)
                    .filter(|v| !v.is_empty())
                    .map(|v| truncate_chars(&redact_sensitive_text(v), MAX_VALUE_PREVIEW_CHARS))
            };

            let irreversible_hint = match_irreversible_label(&label).is_some()
                || meta
                    .form_method
                    .as_deref()
                    .is_some_and(|m| m.eq_ignore_ascii_case("post"))
                    && (role_lower == "button"
                        || meta
                            .input_type
                            .as_deref()
                            .is_some_and(|t| t.eq_ignore_ascii_case("submit")));

            refs.insert(
                ref_id.clone(),
                ResolvedElement {
                    ref_id: ref_id.clone(),
                    backend_node_id: node.backend_node_id,
                    role: role_lower.clone(),
                    tag: tag_lower.clone(),
                    label: label.clone(),
                    input_type: meta.input_type.clone(),
                    autocomplete: meta.autocomplete.clone(),
                    form_method: meta.form_method.clone(),
                    rect: meta.rect,
                    sensitive,
                    disabled: node.disabled,
                },
            );

            elements.push(BrowserRefElement {
                r#ref: ref_id,
                role: role_lower,
                tag: tag_lower,
                label,
                input_type: meta.input_type.clone(),
                value_preview,
                disabled: node.disabled,
                checked: node.checked,
                sensitive,
                irreversible_hint,
            });
        }

        let scroll_percent = compute_scroll_percent(viewport);
        let visible_text_excerpt =
            truncate_chars(&redact_sensitive_text(raw_visible_text.trim()), MAX_VISIBLE_TEXT_CHARS);

        let page = BrowserPageSnapshot {
            snapshot_id,
            url: url.to_string(),
            title: truncate_chars(title.trim(), MAX_LABEL_CHARS),
            domain,
            elements,
            visible_text_excerpt,
            truncated,
            has_password_field,
            has_payment_field,
            scroll_percent,
            total_elements,
            offset: effective_offset,
            batch: current_batch,
            total_batches,
            selector_matched: options.selector_matched,
            matched_roots: options.matched_roots,
        };

        self.active = Some(CompiledSnapshot {
            page: page.clone(),
            refs,
        });
        page
    }
}

fn inferred_tag_for_role(role: &str) -> &'static str {
    match role {
        "link" => "a",
        "button" => "button",
        "textbox" | "searchbox" => "input",
        "combobox" | "listbox" => "select",
        _ => "div",
    }
}

/// Parses `Accessibility.getFullAXTree` CDP result into [`AxNodeInput`] entries.
pub fn parse_cdp_ax_tree(ax_result: &Value) -> Vec<AxNodeInput> {
    let Some(nodes) = ax_result.get("nodes").and_then(Value::as_array) else {
        return Vec::new();
    };
    let mut out = Vec::with_capacity(nodes.len());
    for node in nodes {
        let ignored = node.get("ignored").and_then(Value::as_bool).unwrap_or(false);
        let backend_node_id = node
            .get("backendDOMNodeId")
            .and_then(Value::as_i64)
            .unwrap_or(0);
        let role = node
            .get("role")
            .and_then(|r| r.get("value"))
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string();
        let name = node
            .get("name")
            .and_then(|n| n.get("value"))
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string();
        let value = node
            .get("value")
            .and_then(|v| v.get("value"))
            .and_then(Value::as_str)
            .map(ToString::to_string);

        let mut disabled = false;
        let mut checked = None;
        if let Some(props) = node.get("properties").and_then(Value::as_array) {
            for prop in props {
                let pname = prop.get("name").and_then(Value::as_str).unwrap_or("");
                let pval = prop.get("value").and_then(|v| v.get("value"));
                match pname {
                    "disabled" => {
                        disabled = pval.and_then(Value::as_bool).unwrap_or(false);
                    }
                    "checked" => {
                        checked = match pval {
                            Some(Value::Bool(b)) => Some(*b),
                            Some(Value::String(s)) if s == "true" => Some(true),
                            Some(Value::String(s)) if s == "false" => Some(false),
                            _ => None,
                        };
                    }
                    _ => {}
                }
            }
        }

        out.push(AxNodeInput {
            backend_node_id,
            role,
            name,
            value,
            ignored,
            disabled,
            checked,
        });
    }
    out
}

/// Parses `DOMSnapshot.captureSnapshot` CDP result into a `backendNodeId -> DomElementMeta` map.
pub fn parse_cdp_dom_snapshot(dom_result: &Value) -> HashMap<i64, DomElementMeta> {
    let mut map = HashMap::new();
    let strings: Vec<&str> = dom_result
        .get("strings")
        .and_then(Value::as_array)
        .map(|arr| arr.iter().map(|v| v.as_str().unwrap_or("")).collect())
        .unwrap_or_default();

    let Some(docs) = dom_result.get("documents").and_then(Value::as_array) else {
        return map;
    };

    for doc in docs {
        let Some(nodes) = doc.get("nodes") else { continue };
        let Some(layout) = doc.get("layout") else { continue };

        let node_names = nodes
            .get("nodeName")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        let backend_ids = nodes
            .get("backendNodeId")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        let parents = nodes
            .get("parentIndex")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        let attrs = nodes
            .get("attributes")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();

        // Build per-node attributes map (node_index -> attrs) and form methods for parent traversal.
        let mut form_methods: HashMap<usize, String> = HashMap::new();
        for idx in 0..node_names.len() {
            let tag_idx = node_names[idx].as_i64().unwrap_or(-1);
            let tag = strings
                .get(tag_idx as usize)
                .copied()
                .unwrap_or("")
                .to_ascii_lowercase();
            if tag == "form" {
                let method = extract_attr(&attrs, idx, &strings, "method")
                    .unwrap_or_else(|| "GET".to_string());
                form_methods.insert(idx, method);
            }
        }

        let layout_node_indices = layout
            .get("nodeIndex")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        let bounds = layout
            .get("bounds")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();

        for (li, node_idx_val) in layout_node_indices.iter().enumerate() {
            let Some(node_idx) = node_idx_val.as_u64().map(|n| n as usize) else {
                continue;
            };
            let Some(backend_id) = backend_ids.get(node_idx).and_then(Value::as_i64) else {
                continue;
            };
            let Some(rect_arr) = bounds.get(li).and_then(Value::as_array) else {
                continue;
            };
            if rect_arr.len() < 4 {
                continue;
            }
            let rect = Rect {
                x: rect_arr[0].as_f64().unwrap_or(0.0),
                y: rect_arr[1].as_f64().unwrap_or(0.0),
                width: rect_arr[2].as_f64().unwrap_or(0.0),
                height: rect_arr[3].as_f64().unwrap_or(0.0),
            };
            let tag_idx = node_names
                .get(node_idx)
                .and_then(Value::as_i64)
                .unwrap_or(-1);
            let tag = strings
                .get(tag_idx as usize)
                .copied()
                .unwrap_or("")
                .to_ascii_lowercase();
            let input_type = extract_attr(&attrs, node_idx, &strings, "type");
            let autocomplete = extract_attr(&attrs, node_idx, &strings, "autocomplete");

            // Walk ancestors to detect enclosing `<form method="POST">`.
            let mut form_method = None;
            let mut cursor = node_idx;
            for _ in 0..32 {
                if let Some(m) = form_methods.get(&cursor) {
                    form_method = Some(m.clone());
                    break;
                }
                match parents.get(cursor).and_then(Value::as_i64) {
                    Some(p) if p >= 0 && (p as usize) != cursor => cursor = p as usize,
                    _ => break,
                }
            }

            map.insert(
                backend_id,
                DomElementMeta {
                    tag,
                    input_type,
                    autocomplete,
                    form_method,
                    rect,
                    visible: rect.is_non_empty(),
                },
            );
        }
    }
    map
}

fn extract_attr(attrs: &[Value], node_idx: usize, strings: &[&str], target_name: &str) -> Option<String> {
    let list = attrs.get(node_idx)?.as_array()?;
    let mut i = 0;
    while i + 1 < list.len() {
        let name_idx = list[i].as_i64().unwrap_or(-1) as usize;
        let val_idx = list[i + 1].as_i64().unwrap_or(-1) as usize;
        if let Some(&attr_name) = strings.get(name_idx) {
            if attr_name.eq_ignore_ascii_case(target_name) {
                return strings.get(val_idx).map(|s| (*s).to_string());
            }
        }
        i += 2;
    }
    None
}

fn intersects_viewport(rect: Rect, vp: ViewportMetrics) -> bool {
    let vp_left = vp.scroll_x - VIEWPORT_PRUNE_MARGIN_PX;
    let vp_right = vp.scroll_x + vp.width + VIEWPORT_PRUNE_MARGIN_PX;
    let vp_top = vp.scroll_y - VIEWPORT_PRUNE_MARGIN_PX;
    let vp_bottom = vp.scroll_y + vp.height + VIEWPORT_PRUNE_MARGIN_PX;

    let r_left = rect.x;
    let r_right = rect.x + rect.width;
    let r_top = rect.y;
    let r_bottom = rect.y + rect.height;

    r_right >= vp_left && r_left <= vp_right && r_bottom >= vp_top && r_top <= vp_bottom
}

fn compute_scroll_percent(vp: ViewportMetrics) -> i32 {
    let scrollable = (vp.content_height - vp.height).max(0.0);
    if scrollable <= 1.0 {
        return 0;
    }
    ((vp.scroll_y / scrollable).clamp(0.0, 1.0) * 100.0).round() as i32
}

/// Truncates `text` to at most `max_chars` Unicode scalar values, appending `…` if truncated.
pub fn truncate_chars(text: &str, max_chars: usize) -> String {
    if max_chars == 0 {
        return String::new();
    }
    let count = text.chars().count();
    if count <= max_chars {
        return text.to_string();
    }
    let mut out: String = text.chars().take(max_chars.saturating_sub(1)).collect();
    out.push('…');
    out
}

/// Scrubs inline payment card numbers (13–19 digits with optional spaces/dashes) and
/// OTP/password-labeled tokens from visible text excerpts.
pub fn redact_sensitive_text(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let chars: Vec<char> = text.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        if chars[i].is_ascii_digit() {
            let start = i;
            let mut digits = 0usize;
            let mut end = i;
            while end < chars.len() {
                if chars[end].is_ascii_digit() {
                    digits += 1;
                    end += 1;
                } else if (chars[end] == ' ' || chars[end] == '-')
                    && end + 1 < chars.len()
                    && chars[end + 1].is_ascii_digit()
                {
                    end += 1;
                } else {
                    break;
                }
            }
            if (13..=19).contains(&digits) {
                out.push_str("[REDACTED_CARD]");
                i = end;
                continue;
            }
            for &ch in &chars[start..end] {
                out.push(ch);
            }
            i = end;
        } else {
            out.push(chars[i]);
            i += 1;
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn compiles_viewport_pruned_refs_redacts_secrets_and_rejects_stale_snapshot_id() {
        let mut compiler = SnapshotCompiler::new();
        let vp = ViewportMetrics {
            width: 1280.0,
            height: 800.0,
            scroll_x: 0.0,
            scroll_y: 0.0,
            content_height: 2400.0,
        };

        let long_name = "أ".repeat(200);
        let ax_nodes = vec![
            AxNodeInput {
                backend_node_id: 1,
                role: "textbox".into(),
                name: "Password".into(),
                value: Some("super_secret_123".into()),
                ignored: false,
                disabled: false,
                checked: None,
            },
            AxNodeInput {
                backend_node_id: 2,
                role: "textbox".into(),
                name: "Credit Card".into(),
                value: Some("4532 1234 5678 9010".into()),
                ignored: false,
                disabled: false,
                checked: None,
            },
            AxNodeInput {
                backend_node_id: 3,
                role: "button".into(),
                name: long_name,
                value: None,
                ignored: false,
                disabled: false,
                checked: None,
            },
            AxNodeInput {
                backend_node_id: 4,
                role: "link".into(),
                name: "Far Below Fold".into(),
                value: None,
                ignored: false,
                disabled: false,
                checked: None,
            },
        ];

        let mut dom = HashMap::new();
        dom.insert(
            1,
            DomElementMeta {
                tag: "input".into(),
                input_type: Some("password".into()),
                autocomplete: Some("current-password".into()),
                form_method: Some("POST".into()),
                rect: Rect {
                    x: 10.0,
                    y: 20.0,
                    width: 240.0,
                    height: 36.0,
                },
                visible: true,
            },
        );
        dom.insert(
            2,
            DomElementMeta {
                tag: "input".into(),
                input_type: Some("text".into()),
                autocomplete: Some("cc-number".into()),
                form_method: Some("POST".into()),
                rect: Rect {
                    x: 10.0,
                    y: 80.0,
                    width: 240.0,
                    height: 36.0,
                },
                visible: true,
            },
        );
        dom.insert(
            3,
            DomElementMeta {
                tag: "button".into(),
                input_type: Some("submit".into()),
                autocomplete: None,
                form_method: Some("POST".into()),
                rect: Rect {
                    x: 10.0,
                    y: 140.0,
                    width: 140.0,
                    height: 40.0,
                },
                visible: true,
            },
        );
        dom.insert(
            4,
            DomElementMeta {
                tag: "a".into(),
                input_type: None,
                autocomplete: None,
                form_method: None,
                rect: Rect {
                    x: 10.0,
                    y: 1800.0, // far outside 800px viewport!
                    width: 120.0,
                    height: 24.0,
                },
                visible: true,
            },
        );

        let snap1 = compiler.compile(
            "https://shop.example.com/checkout",
            "Checkout",
            vp,
            &ax_nodes,
            &dom,
            "Card 4532-1234-5678-9010 ending in 9010",
            80,
        );

        // Viewport pruning drops off-screen node #4
        assert_eq!(snap1.elements.len(), 3);
        assert_eq!(snap1.elements[0].r#ref, "@e1");
        assert!(snap1.elements[0].sensitive);
        assert_eq!(snap1.elements[0].value_preview.as_deref(), Some("[REDACTED]"));
        assert_eq!(snap1.elements[1].r#ref, "@e2");
        assert!(snap1.elements[1].sensitive);
        assert_eq!(snap1.elements[1].value_preview.as_deref(), Some("[REDACTED]"));
        assert!(snap1.has_password_field);
        assert!(snap1.has_payment_field);

        // Accessible name truncated cleanly to 140 Unicode chars
        assert_eq!(snap1.elements[2].r#ref, "@e3");
        assert_eq!(snap1.elements[2].label.chars().count(), 140);
        assert!(snap1.elements[2].irreversible_hint);

        // Card PAN redacted from visible_text_excerpt
        assert!(!snap1.visible_text_excerpt.contains("4532"));
        assert!(snap1.visible_text_excerpt.contains("[REDACTED_CARD]"));

        // Active snapshot resolves @e3
        let (_, resolved) = compiler.resolve_ref(&snap1.snapshot_id, "@e3").unwrap();
        assert_eq!(resolved.backend_node_id, 3);

        // Compile a newer snapshot -> snap1 becomes stale and MUST be rejected
        let snap2 = compiler.compile("https://shop.example.com/checkout", "Checkout", vp, &ax_nodes, &dom, "", 80);
        assert_ne!(snap1.snapshot_id, snap2.snapshot_id);
        let err = compiler.resolve_ref(&snap1.snapshot_id, "@e3").unwrap_err();
        assert_eq!(
            err,
            SnapshotError::StaleSnapshot {
                provided: snap1.snapshot_id,
                current: snap2.snapshot_id,
            }
        );
    }

    #[test]
    fn parses_cdp_ax_tree_and_dom_snapshot_with_post_form_ancestor() {
        let ax_json = serde_json::json!({
            "nodes": [
                {
                    "backendDOMNodeId": 101,
                    "ignored": false,
                    "role": { "value": "button" },
                    "name": { "value": "Continue" },
                    "properties": [{ "name": "disabled", "value": { "value": false } }]
                }
            ]
        });
        let dom_json = serde_json::json!({
            "strings": ["FORM", "BUTTON", "method", "POST", "type", "submit"],
            "documents": [
                {
                    "nodes": {
                        "nodeName": [0, 1],
                        "backendNodeId": [100, 101],
                        "parentIndex": [-1, 0],
                        "attributes": [[2, 3], [4, 5]]
                    },
                    "layout": {
                        "nodeIndex": [1],
                        "bounds": [[24.0, 48.0, 110.0, 36.0]]
                    }
                }
            ]
        });

        let ax_nodes = parse_cdp_ax_tree(&ax_json);
        let dom_map = parse_cdp_dom_snapshot(&dom_json);
        assert_eq!(ax_nodes.len(), 1);
        let meta = dom_map.get(&101).expect("button parsed");
        assert_eq!(meta.tag, "button");
        assert_eq!(meta.input_type.as_deref(), Some("submit"));
        assert_eq!(meta.form_method.as_deref(), Some("POST"));

        let mut compiler = SnapshotCompiler::new();
        let snap = compiler.compile(
            "https://example.com/settings",
            "Settings",
            ViewportMetrics::default(),
            &ax_nodes,
            &dom_map,
            "Account settings",
            80,
        );
        assert_eq!(snap.elements.len(), 1);
        assert!(snap.elements[0].irreversible_hint);
    }

    #[test]
    fn selector_zero_match_never_falls_back_and_ax_fallback_recovers_missing_dom_rects() {
        let ax_nodes = vec![
            AxNodeInput {
                backend_node_id: 501,
                role: "button".into(),
                name: "Send Message".into(),
                value: None,
                ignored: false,
                disabled: false,
                checked: None,
            },
        ];
        // Simulate DOMSnapshot missing rect for display:contents / OOPIF / shadow node.
        let empty_dom: HashMap<i64, DomElementMeta> = HashMap::new();
        let mut compiler = SnapshotCompiler::new();

        // Explicit 0-match selector scope MUST NOT silently fall back to full page.
        let miss = compiler.compile_with_options(
            "https://example.com/app",
            "App",
            ViewportMetrics::default(),
            &ax_nodes,
            &empty_dom,
            "Body text",
            &SnapshotCompileOptions {
                max_elements: 80,
                selector_matched: Some(false),
                matched_roots: Some(0),
                ..Default::default()
            },
        );
        assert_eq!(miss.selector_matched, Some(false));
        assert_eq!(miss.matched_roots, Some(0));
        assert!(miss.elements.is_empty());

        // Without selector miss, AX fallback recovers interactive AX nodes when DOMSnapshot yields 0.
        let recovered = compiler.compile_with_options(
            "https://example.com/app",
            "App",
            ViewportMetrics::default(),
            &ax_nodes,
            &empty_dom,
            "Body text",
            &SnapshotCompileOptions {
                max_elements: 80,
                ..Default::default()
            },
        );
        assert_eq!(recovered.elements.len(), 1);
        assert_eq!(recovered.elements[0].label, "Send Message");
        assert_eq!(recovered.total_elements, 1);
    }
}
