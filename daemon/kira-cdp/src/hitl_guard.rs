//! Deterministic Rust pre-click HITL classifier and red-box JPEG screenshot annotator.
//!
//! Never delegates safety decisions to an LLM:
//! - Password, payment, OTP/2FA, Passkey/WebAuthn, and CAPTCHA/human-verification elements
//!   ALWAYS escalate to [`Decision::RequireHumanTakeover`] (pausing & blinding the LLM).
//! - EN + AR irreversible action verbs, `<form method="POST">` submissions, and sensitive URL
//!   paths (`/checkout`, `/pay`, `/oauth/authorize`, `/settings/security`) ALWAYS escalate to
//!   [`Decision::RequireHitl`] accompanied by a red-box annotated JPEG screenshot of the target.

use std::io::Cursor;

use image::codecs::jpeg::JpegEncoder;
use image::{ImageFormat, Rgb};
use imageproc::drawing::draw_hollow_rect_mut;
use imageproc::rect::Rect as ImgRect;
use serde::{Deserialize, Serialize};
use thiserror::Error;
use url::Url;

/// CSS-pixel bounding box for an element on the page.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Rect {
    pub x: f64,
    pub y: f64,
    pub width: f64,
    pub height: f64,
}

impl Rect {
    pub fn center(self) -> (f64, f64) {
        (self.x + self.width / 2.0, self.y + self.height / 2.0)
    }

    pub fn is_non_empty(self) -> bool {
        self.width > 0.5 && self.height > 0.5
    }
}

/// Reason why the browser must hand direct interactive control to the human user.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TakeoverReason {
    PasswordInput,
    PaymentInput,
    OtpOr2fa,
    CaptchaOrChallenge,
    PasskeyOrWebAuthn,
}

/// Deterministic decision returned prior to any browser interaction.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "decision", rename_all = "snake_case")]
pub enum Decision {
    Allow,
    RequireHitl {
        summary: String,
        matched_rule: String,
        target_rect: Option<Rect>,
    },
    RequireHumanTakeover {
        reason: TakeoverReason,
        detail: String,
    },
}

/// Action kind being evaluated by the pre-click guard.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ActionKind {
    Click,
    Type { submit: bool },
    Select,
    PressEnter,
    Scroll,
}

/// Deterministic metadata describing the target element and current page.
#[derive(Debug, Clone)]
pub struct ActionTarget<'a> {
    pub page_url: &'a str,
    pub action: ActionKind,
    pub role: &'a str,
    pub tag: &'a str,
    pub label: &'a str,
    pub input_type: Option<&'a str>,
    pub autocomplete: Option<&'a str>,
    pub form_method: Option<&'a str>,
    pub rect: Option<Rect>,
}

const EN_IRREVERSIBLE_PHRASES: &[&str] = &[
    "place order",
    "complete purchase",
    "complete order",
    "pay now",
    "buy now",
    "confirm order",
    "confirm payment",
    "confirm purchase",
    "grant access",
    "allow access",
    "delete account",
    "sign out",
];

const EN_IRREVERSIBLE_WORDS: &[&str] = &[
    "post",
    "publish",
    "tweet",
    "reply",
    "send",
    "buy",
    "pay",
    "checkout",
    "confirm",
    "delete",
    "remove",
    "authorize",
    "submit",
    "purchase",
    "transfer",
    "wire",
];

/// Arabic irreversible verbs & phrases stored in normalized form (hamza/alef unified).
const AR_IRREVERSIBLE_PHRASES: &[&str] = &[
    "اتمام الشراء",
    "تاكيد الطلب",
    "تاكيد الدفع",
    "ارسال الطلب",
    "تقديم الطلب",
    "حذف الحساب",
    "منح الصلاحيه",
];

const AR_IRREVERSIBLE_WORDS: &[&str] = &[
    "نشر",
    "ارسال",
    "شراء",
    "دفع",
    "ادفع",
    "تاكيد",
    "حذف",
    "احذف",
    "ازاله",
    "موافقه",
    "تخويل",
    "تحويل",
];

const SENSITIVE_URL_PATH_PREFIXES: &[&str] = &[
    "/checkout",
    "/pay",
    "/payment",
    "/payments",
    "/billing",
    "/oauth/authorize",
    "/oauth2/authorize",
    "/authorize",
    "/settings/security",
    "/settings/password",
    "/settings/tokens",
    "/account/delete",
    "/transfer",
];

const CAPTCHA_MARKERS: &[&str] = &[
    "i'm not a robot",
    "im not a robot",
    "verify you are human",
    "are you human",
    "human verification",
    "recaptcha",
    "hcaptcha",
    "turnstile",
    "cloudflare challenge",
    "لست روبوت",
    "التحقق البشري",
    "تحقق انك انسان",
];

const PASSKEY_MARKERS: &[&str] = &[
    "passkey",
    "security key",
    "webauthn",
    "touch id",
    "face id",
    "مفتاح المرور",
    "مفتاح مرور",
    "مفتاح الامان",
];

const PASSWORD_LABEL_MARKERS: &[&str] = &[
    "password",
    "passcode",
    "passphrase",
    "pin code",
    "كلمه المرور",
    "كلمه السر",
    "الرقم السري",
];

const PAYMENT_LABEL_MARKERS: &[&str] = &[
    "card number",
    "credit card",
    "debit card",
    "cvv",
    "cvc",
    "security code",
    "expiration date",
    "expiry",
    "iban",
    "routing number",
    "رقم البطاقه",
    "بطاقه ائتمان",
    "رمز الامان",
    "تاريخ الانتهاء",
];

const OTP_LABEL_MARKERS: &[&str] = &[
    "one-time",
    "one time code",
    "otp",
    "verification code",
    "2fa",
    "two-factor",
    "authenticator code",
    "sms code",
    "رمز التحقق",
    "كود التحقق",
    "رمز التاكيد",
];

/// Normalizes Arabic orthographic variants (`أ`/`إ`/`آ` -> `ا`, `ة` -> `ه`, `ى` -> `ي`, strips tashkeel/tatweel),
/// strips invisible/zero-width/bidi Unicode format characters, collapses whitespace runs,
/// and lowercases characters for deterministic matching.
pub fn normalize_for_match(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut prev_space = true;
    for ch in input.chars() {
        match ch {
            // Strip Arabic diacritics (tashkeel), tatweel, soft hyphen, zero-width & bidi controls
            '\u{064B}'..='\u{065F}'
            | '\u{0670}'
            | '\u{0640}'
            | '\u{00AD}'
            | '\u{200B}'..='\u{200F}'
            | '\u{202A}'..='\u{202E}'
            | '\u{2060}'
            | '\u{2066}'..='\u{2069}'
            | '\u{FEFF}' => continue,
            c if c.is_whitespace() => {
                if !prev_space {
                    out.push(' ');
                    prev_space = true;
                }
            }
            'أ' | 'إ' | 'آ' | 'ٱ' => {
                out.push('ا');
                prev_space = false;
            }
            'ة' => {
                out.push('ه');
                prev_space = false;
            }
            'ى' => {
                out.push('ي');
                prev_space = false;
            }
            'ؤ' => {
                out.push('و');
                prev_space = false;
            }
            'ئ' => {
                out.push('ي');
                prev_space = false;
            }
            c => {
                for lower in c.to_lowercase() {
                    out.push(lower);
                }
                prev_space = false;
            }
        }
    }
    if out.ends_with(' ') {
        out.pop();
    }
    out
}

fn percent_decode_lossy(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            let hi = (bytes[i + 1] as char).to_digit(16);
            let lo = (bytes[i + 2] as char).to_digit(16);
            if let (Some(h), Some(l)) = (hi, lo) {
                out.push(((h << 4) | l) as u8);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn contains_word_token(haystack: &str, needle: &str) -> bool {
    haystack
        .split(|c: char| !c.is_alphanumeric())
        .any(|tok| tok == needle)
}

/// Returns the matched EN/AR irreversible verb/phrase if the label indicates an irreversible action.
pub fn match_irreversible_label(label: &str) -> Option<&'static str> {
    let norm = normalize_for_match(label);
    for &phrase in EN_IRREVERSIBLE_PHRASES {
        if norm.contains(phrase) {
            return Some(phrase);
        }
    }
    for &phrase in AR_IRREVERSIBLE_PHRASES {
        if norm.contains(phrase) {
            return Some(phrase);
        }
    }
    for &word in EN_IRREVERSIBLE_WORDS {
        if contains_word_token(&norm, word) {
            return Some(word);
        }
    }
    for &word in AR_IRREVERSIBLE_WORDS {
        if contains_word_token(&norm, word) {
            return Some(word);
        }
    }
    None
}

/// Detects whether a field or target is a password input.
pub fn is_password_target(input_type: Option<&str>, autocomplete: Option<&str>, label: &str) -> bool {
    if input_type.is_some_and(|t| t.eq_ignore_ascii_case("password")) {
        return true;
    }
    if autocomplete.is_some_and(|ac| ac.to_ascii_lowercase().contains("password")) {
        return true;
    }
    let norm = normalize_for_match(label);
    PASSWORD_LABEL_MARKERS.iter().any(|m| norm.contains(m))
}

/// Detects whether a field or target is a payment/card input.
pub fn is_payment_target(autocomplete: Option<&str>, label: &str) -> bool {
    if autocomplete.is_some_and(|ac| {
        let lower = ac.to_ascii_lowercase();
        lower.contains("cc-number")
            || lower.contains("cc-csc")
            || lower.contains("cc-exp")
            || lower.contains("cc-name")
            || lower.starts_with("cc-")
    }) {
        return true;
    }
    let norm = normalize_for_match(label);
    PAYMENT_LABEL_MARKERS.iter().any(|m| norm.contains(m))
}

/// Detects whether a field or target is an OTP/2FA verification input.
pub fn is_otp_target(autocomplete: Option<&str>, label: &str) -> bool {
    if autocomplete.is_some_and(|ac| ac.to_ascii_lowercase().contains("one-time-code")) {
        return true;
    }
    let norm = normalize_for_match(label);
    OTP_LABEL_MARKERS.iter().any(|m| norm.contains(m))
}

/// Detects whether the current URL path or SPA hash fragment is sensitive
/// (`/checkout`, `/pay`, `/oauth/authorize`, `/settings/security`, etc.), after percent-decoding.
pub fn matched_sensitive_url_path(page_url: &str) -> Option<&'static str> {
    let parsed = Url::parse(page_url).ok()?;
    let decoded_path = percent_decode_lossy(&percent_decode_lossy(parsed.path())).to_ascii_lowercase();
    for &prefix in SENSITIVE_URL_PATH_PREFIXES {
        if decoded_path == prefix
            || decoded_path.starts_with(&format!("{prefix}/"))
            || decoded_path.contains(prefix)
        {
            return Some(prefix);
        }
    }
    if let Some(frag) = parsed.fragment() {
        let decoded_frag = percent_decode_lossy(&percent_decode_lossy(frag)).to_ascii_lowercase();
        for &prefix in SENSITIVE_URL_PATH_PREFIXES {
            if decoded_frag == prefix
                || decoded_frag.starts_with(&format!("{prefix}/"))
                || decoded_frag.contains(prefix)
            {
                return Some(prefix);
            }
        }
    }
    None
}

/// Deterministic pre-click / pre-interaction classifier.
pub fn classify_action(target: &ActionTarget<'_>) -> Decision {
    if matches!(target.action, ActionKind::Scroll) {
        return Decision::Allow;
    }

    let norm_label = normalize_for_match(target.label);

    // 1. Human takeover checks (highest priority — pauses & blinds LLM completely).
    if is_password_target(target.input_type, target.autocomplete, target.label) {
        return Decision::RequireHumanTakeover {
            reason: TakeoverReason::PasswordInput,
            detail: "Password field requires direct human entry with Kira paused and blind.".into(),
        };
    }
    if is_payment_target(target.autocomplete, target.label) {
        return Decision::RequireHumanTakeover {
            reason: TakeoverReason::PaymentInput,
            detail: "Payment/card field requires direct human entry with Kira paused and blind.".into(),
        };
    }
    if is_otp_target(target.autocomplete, target.label) {
        return Decision::RequireHumanTakeover {
            reason: TakeoverReason::OtpOr2fa,
            detail: "One-time verification code requires direct human entry.".into(),
        };
    }
    if CAPTCHA_MARKERS.iter().any(|m| norm_label.contains(m)) {
        return Decision::RequireHumanTakeover {
            reason: TakeoverReason::CaptchaOrChallenge,
            detail: "Human verification / CAPTCHA challenge handed directly to the user.".into(),
        };
    }
    if PASSKEY_MARKERS.iter().any(|m| norm_label.contains(m)) {
        return Decision::RequireHumanTakeover {
            reason: TakeoverReason::PasskeyOrWebAuthn,
            detail: "Passkey / WebAuthn sign-in requires direct human interaction.".into(),
        };
    }

    // 2. Irreversible EN + AR verbs on interactive controls.
    if let Some(matched) = match_irreversible_label(target.label) {
        let display_label = target.label.trim();
        return Decision::RequireHitl {
            summary: format!("Confirm action \"{display_label}\" (matched rule: {matched})"),
            matched_rule: format!("irreversible_verb:{matched}"),
            target_rect: target.rect,
        };
    }

    // 3. `<form method="POST">` submission check.
    let is_post_form = target
        .form_method
        .is_some_and(|m| m.eq_ignore_ascii_case("post"));
    let is_submitting_action = match target.action {
        ActionKind::PressEnter => true,
        ActionKind::Type { submit } => submit,
        ActionKind::Click => {
            target
                .input_type
                .is_some_and(|t| t.eq_ignore_ascii_case("submit") || t.eq_ignore_ascii_case("image"))
                || target.tag.eq_ignore_ascii_case("button")
                || target.role.eq_ignore_ascii_case("button")
        }
        ActionKind::Select | ActionKind::Scroll => false,
    };
    if is_post_form && is_submitting_action {
        return Decision::RequireHitl {
            summary: format!(
                "Confirm POST form submission on \"{}\"",
                target.label.trim()
            ),
            matched_rule: "form_method:POST".into(),
            target_rect: target.rect,
        };
    }

    // 4. Sensitive URL path check (`/checkout`, `/pay`, `/oauth/authorize`, `/settings/security`).
    if let Some(path_rule) = matched_sensitive_url_path(target.page_url) {
        return Decision::RequireHitl {
            summary: format!(
                "Confirm interaction on sensitive page ({path_rule}): \"{}\"",
                target.label.trim()
            ),
            matched_rule: format!("sensitive_path:{path_rule}"),
            target_rect: target.rect,
        };
    }

    Decision::Allow
}

#[derive(Debug, Error)]
pub enum AnnotateError {
    #[error("failed to decode screenshot JPEG: {0}")]
    Decode(#[from] image::ImageError),
    #[error("screenshot image has zero dimensions")]
    EmptyImage,
}

/// Draws a bold red bounding rectangle (with outer white halo for contrast) around `target_rect`
/// on top of a raw JPEG screenshot and re-encodes to JPEG.
pub fn annotate_red_box_jpeg(
    jpeg_bytes: &[u8],
    target_rect: Rect,
    device_scale_factor: f64,
) -> Result<Vec<u8>, AnnotateError> {
    let mut img = image::load_from_memory_with_format(jpeg_bytes, ImageFormat::Jpeg)?.to_rgb8();
    let (img_w, img_h) = img.dimensions();
    if img_w == 0 || img_h == 0 {
        return Err(AnnotateError::EmptyImage);
    }

    let scale = if device_scale_factor.is_finite() && device_scale_factor > 0.0 {
        device_scale_factor
    } else {
        1.0
    };

    let x0 = ((target_rect.x * scale).round() as i32).clamp(0, (img_w - 1) as i32);
    let y0 = ((target_rect.y * scale).round() as i32).clamp(0, (img_h - 1) as i32);
    let rw = ((target_rect.width * scale).round() as i32)
        .max(4)
        .min((img_w as i32) - x0);
    let rh = ((target_rect.height * scale).round() as i32)
        .max(4)
        .min((img_h as i32) - y0);

    let red = Rgb([235u8, 38u8, 38u8]);
    let white = Rgb([255u8, 255u8, 255u8]);

    // 1px outer white contrast halo
    if x0 >= 1 && y0 >= 1 && x0 + rw + 1 < img_w as i32 && y0 + rh + 1 < img_h as i32 {
        let halo = ImgRect::at(x0 - 1, y0 - 1).of_size((rw + 2) as u32, (rh + 2) as u32);
        draw_hollow_rect_mut(&mut img, halo, white);
    }

    // 4px crimson red bounding box
    for inset in 0..4 {
        let w = rw - inset * 2;
        let h = rh - inset * 2;
        if w <= 0 || h <= 0 {
            break;
        }
        let rect = ImgRect::at(x0 + inset, y0 + inset).of_size(w as u32, h as u32);
        draw_hollow_rect_mut(&mut img, rect, red);
    }

    let mut out = Cursor::new(Vec::with_capacity(jpeg_bytes.len() + 2048));
    let mut encoder = JpegEncoder::new_with_quality(&mut out, 82);
    encoder.encode_image(&img)?;
    Ok(out.into_inner())
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::RgbImage;

    fn sample_click<'a>(url: &'a str, label: &'a str) -> ActionTarget<'a> {
        ActionTarget {
            page_url: url,
            action: ActionKind::Click,
            role: "button",
            tag: "button",
            label,
            input_type: None,
            autocomplete: None,
            form_method: None,
            rect: Some(Rect {
                x: 20.0,
                y: 30.0,
                width: 120.0,
                height: 40.0,
            }),
        }
    }

    #[test]
    fn irreversible_en_and_ar_verbs_always_escalate_to_hitl() {
        for label in [
            "Place Order",
            "Post",
            "Publish Article",
            "Tweet",
            "Reply",
            "Send Message",
            "Buy Now",
            "Pay $49.00",
            "Proceed to Checkout",
            "Confirm Transfer",
            "Delete Project",
            "Remove Member",
            "Authorize App",
            "Submit Form",
            "نشر",
            "إرسال",
            "ارسال الرسالة",
            "شراء الآن",
            "دفع",
            "تأكيد",
            "حذف",
            "موافقة",
            "إتمام الشراء",
            "اتمام الشراء",
        ] {
            let dec = classify_action(&sample_click("https://example.com/app", label));
            assert!(
                matches!(dec, Decision::RequireHitl { .. }),
                "expected RequireHitl for '{label}', got {dec:?}"
            );
        }
    }

    #[test]
    fn password_payment_otp_captcha_escalate_to_human_takeover() {
        let pwd = ActionTarget {
            page_url: "https://example.com/login",
            action: ActionKind::Type { submit: false },
            role: "textbox",
            tag: "input",
            label: "Account field",
            input_type: Some("password"),
            autocomplete: Some("current-password"),
            form_method: Some("POST"),
            rect: None,
        };
        assert!(matches!(
            classify_action(&pwd),
            Decision::RequireHumanTakeover {
                reason: TakeoverReason::PasswordInput,
                ..
            }
        ));

        let card = ActionTarget {
            page_url: "https://shop.example.com/cart",
            action: ActionKind::Type { submit: false },
            role: "textbox",
            tag: "input",
            label: "Card Number",
            input_type: Some("text"),
            autocomplete: Some("cc-number"),
            form_method: None,
            rect: None,
        };
        assert!(matches!(
            classify_action(&card),
            Decision::RequireHumanTakeover {
                reason: TakeoverReason::PaymentInput,
                ..
            }
        ));

        let captcha = sample_click("https://example.com/login", "I'm not a robot");
        assert!(matches!(
            classify_action(&captcha),
            Decision::RequireHumanTakeover {
                reason: TakeoverReason::CaptchaOrChallenge,
                ..
            }
        ));
    }

    #[test]
    fn post_form_and_sensitive_paths_escalate_while_safe_nav_allows() {
        let post_btn = ActionTarget {
            page_url: "https://example.com/profile",
            action: ActionKind::Click,
            role: "button",
            tag: "button",
            label: "Save Changes",
            input_type: Some("submit"),
            autocomplete: None,
            form_method: Some("POST"),
            rect: None,
        };
        assert!(matches!(
            classify_action(&post_btn),
            Decision::RequireHitl { .. }
        ));

        for path_url in [
            "https://shop.example.com/checkout/step-2",
            "https://bank.example.com/pay",
            "https://id.example.com/oauth/authorize?client_id=1",
            "https://app.example.com/settings/security",
        ] {
            let dec = classify_action(&sample_click(path_url, "Continue"));
            assert!(
                matches!(dec, Decision::RequireHitl { .. }),
                "expected RequireHitl on {path_url}, got {dec:?}"
            );
        }

        let safe = sample_click("https://docs.example.com/guide", "Next Page");
        assert_eq!(classify_action(&safe), Decision::Allow);
    }

    #[test]
    fn defeats_zero_width_obfuscation_whitespace_padding_image_submit_and_encoded_spa_paths() {
        // Invisible zero-width, soft-hyphen, bidi marks, and multi-whitespace runs cannot bypass verbs
        for obfuscated in [
            "P\u{200B}a\u{200D}y   \t Now",
            "Place\u{00AD}\u{200C}   Order",
            "\u{202E}Buy\u{202C}  \u{FEFF}Now",
            "ن\u{200C}ش\u{200B}ر",
            "إتمام\u{200E}   الشراء",
        ] {
            let dec = classify_action(&sample_click("https://example.com/app", obfuscated));
            assert!(
                matches!(dec, Decision::RequireHitl { .. }),
                "obfuscated label '{obfuscated}' must trigger RequireHitl, got {dec:?}"
            );
        }

        // <input type="image"> inside a POST form acts as a form submission control
        let image_submit = ActionTarget {
            page_url: "https://example.com/profile",
            action: ActionKind::Click,
            role: "img",
            tag: "input",
            label: "Go",
            input_type: Some("image"),
            autocomplete: None,
            form_method: Some("POST"),
            rect: None,
        };
        assert!(matches!(
            classify_action(&image_submit),
            Decision::RequireHitl { .. }
        ));

        // Percent-encoded paths and SPA hash fragments must still match sensitive routes
        for sensitive in [
            "https://shop.example.com/%63heckout/step-2",
            "https://shop.example.com/%2563heckout",
            "https://app.example.com/#/settings/security",
            "https://bank.example.com/app#%2Fpay%2Fconfirm",
        ] {
            assert!(
                matched_sensitive_url_path(sensitive).is_some(),
                "expected sensitive URL match for {sensitive}"
            );
            let dec = classify_action(&sample_click(sensitive, "Continue"));
            assert!(
                matches!(dec, Decision::RequireHitl { .. }),
                "expected RequireHitl on {sensitive}, got {dec:?}"
            );
        }
    }

    #[test]
    fn red_box_jpeg_annotator_draws_visible_red_border() {
        // Generate a clean white 200x120 JPEG image
        let img = RgbImage::from_pixel(200, 120, Rgb([250, 250, 250]));
        let mut raw_jpeg = Cursor::new(Vec::new());
        JpegEncoder::new_with_quality(&mut raw_jpeg, 95)
            .encode_image(&img)
            .unwrap();

        let rect = Rect {
            x: 40.0,
            y: 30.0,
            width: 80.0,
            height: 40.0,
        };
        let annotated_bytes = annotate_red_box_jpeg(&raw_jpeg.into_inner(), rect, 1.0).unwrap();
        let decoded = image::load_from_memory_with_format(&annotated_bytes, ImageFormat::Jpeg)
            .unwrap()
            .to_rgb8();

        // Pixel on top border (x=60, y=31) must be distinctly red (high R, low G/B)
        let border_px = decoded.get_pixel(60, 31);
        assert!(
            border_px[0] > 180 && border_px[1] < 90 && border_px[2] < 90,
            "expected red border pixel, got {border_px:?}"
        );
        // Pixel inside interior (x=80, y=50) stays near white
        let inner_px = decoded.get_pixel(80, 50);
        assert!(
            inner_px[0] > 230 && inner_px[1] > 230 && inner_px[2] > 230,
            "expected white interior pixel, got {inner_px:?}"
        );
    }
}
