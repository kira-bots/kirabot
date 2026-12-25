#!/usr/bin/env python3
"""Writes testing/ui-workflows/{android,ios}/live.yaml: real OpenCode Go and Gemini models through Kira's real UI,
by way of the loopback key-injecting relay (testing/ci/live-relay.py). Run from the repository root:
python3 testing/ci/gen-live-ui-flows.py"""
import json
import sys

APP = "dev.kira.app.uitest"
RELAY = "http://127.0.0.1:8767"
OPENCODE_MODEL = "deepseek-v4.1-flash"
GEMINI_MODEL = "gemini-3.5-flash-lite"


# The long reply the live flows stop mid-stream; live-openai.yml's relay check names the same prompt.
# It must outlast the Stop checks on a slow iOS simulator (a 700-word reply ended first in 46936143979), yet its
# regenerated copy must finish within one 30 s element.wait (a 2,000-word reply took 33.5 s in 46952718075).
STOP_PROMPT = "Write a 1,200-word story about a lighthouse keeper."


def flow(target):
    ios = target == "ios"
    steps = []

    def step(summary, action=None, expect=None, timeout=8000):
        s = {"summary": summary}
        if action:
            s["action"] = action
        if expect is not None:
            s["expect"] = {"element": expect, "timeout_ms": timeout}
        steps.append(s)

    def sel(**kw):
        return dict(kw)

    def tag(tid, **kw):
        return {("accessibility_id" if ios else "resource_id"): tid, **kw}

    def present(selector):
        return {"selector": selector, "state": "present"}

    def absent(selector):
        return {"selector": selector, "state": "absent"}

    def tap(summary, selector, expect=None, timeout=8000):
        step(summary, {"selector": selector}, expect, timeout)

    def wait(summary, selector, timeout=15000, state="present"):
        step(summary, {"command": "element.wait", "params": {"selector": selector, "state": state, "timeout_ms": timeout}},
             {"selector": selector, "state": state}, 10000)

    def type_into(summary, rid, text, check=True):
        params = {"text": text, "replace": not ios, "selector": tag(rid)}
        if ios:
            params["method"] = "native"
        # Every typed field is read back on both targets: live Android run 46904712004 lost a URL while its step passed.
        if check:
            expect = present(tag(rid, value_contains=text) if ios else tag(rid, text_contains=text))
        else:
            expect = None
        step(summary, {"command": "text.insert", "params": params}, expect, 5000)

    def settle(summary="Let the menu finish opening before choosing an item."):
        if not ios:
            step(summary, {"command": "screenshot.capture", "params": {"wait_stable_ms": 400, "timeout_ms": 5000}})

    def shot(summary):
        step(summary, {"command": "screenshot.capture", "params": {"wait_stable_ms": 500, "timeout_ms": 10000}})

    def dismiss_keyboard(summary="Dismiss the keyboard.", expect=None):
        step(summary, {"command": "keyboard.dismiss", "params": {}}, expect)

    def open_settings():
        tap("Open the Settings tab.",
            sel(role="button", label="Settings", visible=True) if ios else tag("nav.settings", visible=True),
            present(tag("settings.group.models")))
        tap("Open Models & Context.", tag("settings.group.models", visible=True),
            present(tag("settings.models")))

    def add_relay_provider(name, path, model):
        tap(f"Open the provider setup form for the {name} relay.", tag("settings.models", visible=True),
            present(tag("model.provider")))
        tap("Open the provider list.", tag("model.provider", visible=True),
            present(sel(label="OpenAI-compatible") if ios else tag("model.provider.compatible")))
        tap("Choose an OpenAI-compatible provider.",
            sel(label="OpenAI-compatible") if ios else tag("model.provider.compatible", visible=True),
            present(tag("model.endpoint")))
        type_into(f"Point it at the runner's {name} relay, which adds the real key outside the app.", "model.endpoint", f"{RELAY}/{path}/v1")
        type_into(f"Use {model} as the account's main model.", "model.id", model)
        dismiss_keyboard(expect=present(tag("model.save", visible=True, enabled=True)))
        if ios:
            wait("Wait for the Save provider button after the keyboard closes.", sel(role="button", label="Save provider", visible=True, enabled=True), 10000)
            step("Save the provider: the setup form closes.",
                 {"command": "element.perform_action", "params": {"action": "click", "selector": {"role": "button", "label": "Save provider", "visible": True, "enabled": True}}},
                 absent(tag("model.save")), 10000)
            wait(f"Settings lists {model}.", sel(text_contains=model, visible=True), 10000)
        else:
            tap("Save the provider: the setup form closes.", tag("model.save", visible=True),
                absent(tag("model.save")), 10000)
            wait(f"Settings lists {model}.", sel(text_contains=model, visible=True), 10000)

    def new_chat():
        tap("Open the Chats menu.",
            sel(role="button", label="More options", visible=True) if ios else tag("shell.more", visible=True),
            present(sel(label="New chat") if ios else tag("menu.new-chat")))
        settle()
        tap("Start a new conversation.",
            sel(role="button", label="New chat", index=0) if ios else tag("menu.new-chat", visible=True),
            present(tag("chat.shortcut.0") if ios else tag("chat.empty")))

    def choose_model(model):
        tap("Open the model picker from the chat header.",
            sel(label_contains="Change model"),
            present(tag("picker.auto") if ios else tag("picker.sheet")))
        type_into(f"Search the picker for {model}.", "picker.search", model, check=False)
        # picker.model.<id> tags routes only; the provider catalog's card for the same id is picker.catalog.<id>.
        item = tag(f"picker.model.{model}") if ios else tag(f"picker.model.{model}", within={"resource_id": "picker.list"})
        wait(f"The picker lists {model}.", item, 20000)
        dismiss_keyboard("Dismiss the keyboard before choosing the model.", present(item))
        tap(f"Choose {model} for this chat.", item, absent(tag("picker.auto") if ios else tag("picker.sheet")), 10000)
        step("The chat header names the chosen model.", None, present(sel(label_contains=f"Model: {model}")))

    def no_error():
        # "Answered by" also shows under a failed reply (live Android run 46799563730), so check the error banner too.
        step("The turn did not fail: no error banner.", None, absent(tag("chat.error")), 5000)

    def ask(summary, text, answer, timeout=30000, match=None):
        type_into(summary, "chat.composer.input", text)
        tap("Send it.", tag("chat.composer.send", visible=True))
        # Selectors match case-sensitively, so a capitalized one-word answer ("Teal.") is matched without its first letter.
        wait(f"The real model answers with {answer!r}, which the question does not contain.", sel(text_contains=match or answer), timeout)
        step("The reply names the route that answered it.", None, present(tag("chat.reply.route")))
        wait("The turn finished.", tag("chat.composer.voice"), 30000)
        no_error()

    # 1. Providers, set up through the real form.
    # The store is empty, so Kira opens on its first-run guide; skipping it is what a user who sets up providers
    # themselves would do, and the guide stays reachable from Settings.
    step("Start the live provider workflow from a fresh app: the first-run guide opens.",
         {"command": "app.restart", "params": {"id": APP, "wait_ready": True}},
         present(tag("onboarding.skip") if ios else tag("onboarding.root")), 10000)
    tap("Skip the guide for now.", tag("onboarding.skip", visible=True),
        present(sel(role="button", label="More options", visible=True) if ios else tag("shell.more", visible=True)), 10000)
    open_settings()
    add_relay_provider("OpenCode Go", "opencode", OPENCODE_MODEL)
    add_relay_provider("Gemini", "gemini", GEMINI_MODEL)
    # Settings' model row names only the account saved last; the picker below shows both accounts' models.
    shot("Capture Settings with both live providers.")
    tap("Return to Settings root.",
        sel(role="button", label="Back", visible=True) if ios else tag("shell.back", visible=True),
        present(tag("settings.group.models")))
    tap("Return to Home chat.",
        sel(role="button", label="Home", visible=True) if ios else tag("nav.chat", visible=True),
        present(tag("chat.composer.input") if ios else tag("chat.root")))

    # 2. A real OpenCode Go model chosen in the picker, then the same chat switched to a real Gemini model.
    new_chat()
    choose_model(OPENCODE_MODEL)
    ask("Ask the OpenCode Go model a question with a checkable answer.", "What is 17 times 3? Reply with only the number.", "51")
    shot("Capture the OpenCode Go reply with its route label.")
    choose_model(GEMINI_MODEL)
    ask("Ask the Gemini model a question with a checkable answer.", "What is the capital of Japan? Reply with only the city name.", "Tokyo")
    if not ios:
        # AXe, the iOS simulator driver, types ASCII only: typing Arabic returned HTTP 502 driver_error (live 46803648288).
        ask("Ask in Arabic.", "ما عاصمة مصر؟ أجب بكلمة واحدة فقط.", "القاهرة")
    shot("Capture the Gemini replies.")

    # 3. Restart: the chat, its replies and the manual model choice survive.
    step("Restart Kira.", {"command": "app.restart", "params": {"id": APP, "wait_ready": True}})
    wait("The restored chat is shown.", sel(label_contains="Change model"), 20000)
    step("The manual Gemini choice survived the restart.", None, present(sel(label_contains=f"Model: {GEMINI_MODEL}")), 10000)
    if ios:
        step("The Gemini reply survived the restart.", None, present(sel(text_contains="Tokyo")), 10000)
    else:
        step("The Arabic reply survived the restart.", None, present(sel(text_contains="القاهرة")), 10000)

    # 4. Automatic memory from a real model. Extraction runs once a chat has been quiet for 20 seconds, so the
    # stop/regenerate chat runs while this one waits.
    new_chat()
    type_into("Tell Kira two things about yourself.", "chat.composer.input",
              # Two sentences: extraction quotes the user's whole sentence, and a quote that also holds the allergy is
              # treated as sensitive (the stored quote would reveal it), so a shared sentence keeps teal waiting too.
              "Please remember two things. My favorite color is teal. I am also allergic to penicillin.")
    tap("Send it.", tag("chat.composer.send", visible=True))
    wait("The real model answers.", tag("chat.reply.route"), 30000)
    wait("The turn finished.", tag("chat.composer.voice"), 30000)
    no_error()
    # 5. Streaming, Stop and Regenerate on a real model, in a chat of its own so the long reply cannot satisfy
    # another step's text check.
    new_chat()
    choose_model(OPENCODE_MODEL)
    type_into("Ask for a long answer, so the reply is still streaming when Stop is pressed.", "chat.composer.input",
              STOP_PROMPT)
    tap("Send it.", tag("chat.composer.send", visible=True))
    wait("Stop is offered while the real reply streams in.", tag("chat.composer.stop"), 20000)
    # Stop is tapped straight after it appears: Stop is shown only while the reply streams, and the relay log checks that
    # the app closed a live stream early. A screenshot here (5.5 s on a loaded iOS host) let gpt-4o-mini finish the
    # whole story first (live run 47018566406); 700- and 2,000-word asks streamed for about 12 s either way.
    tap("Stop the reply while it streams.", tag("chat.composer.stop"))
    wait("The turn ends and the composer is ready again.", tag("chat.composer.voice"), 15000)
    shot("Capture the stopped reply with its partial text.")
    step("The reply is marked as stopped.", None, present(sel(text_contains="Stopped")))
    step("The stopped reply can be regenerated.", None, present(tag("chat.message.regenerate")))
    if not ios:
        dismiss_keyboard("Dismiss the software keyboard.")
    tap("Regenerate the stopped reply.", tag("chat.message.regenerate", visible=True))
    wait("A second version is selected.", sel(text_contains="2 / 2"), 20000)
    wait("The regenerated reply finishes.", tag("chat.composer.voice"), 30000)
    wait("The first version is still available.", tag("chat.message.reply.previous", visible=True, enabled=True), 15000)
    shot("Capture the regenerated reply and its version selector.")

    # 6. The ordinary fact was saved, the health fact waits for confirmation.
    tap("Open Memory.",
        sel(role="button", label="Memory", visible=True) if ios else tag("nav.memory", visible=True),
        present(tag("memory.filter.preferences") if ios else tag("memory.root")))
    # The model's own memory_save copies wait for confirmation; extraction, once the chat has been quiet for 20 seconds,
    # saves the ordinary fact and settles its waiting copy (live run 46803336826 opened Memory after 14 s).
    wait("Extraction saved one memory automatically.", sel(text_contains="All (1)"), 30000)
    wait("The favorite color is the saved memory.",
         sel(text_contains="teal") if ios else sel(text_contains="teal", within={"resource_id": "memory.list"}), 15000)
    wait("The health fact waits for confirmation instead of being saved.", sel(label_contains="Save: "), 15000)
    shot("Capture the saved memory and the one waiting for confirmation.")
    tap("Confirm the health fact.", sel(label_contains="Save: "))
    wait("Nothing is left to confirm.", sel(label_contains="Save: "), 15000, state="absent")
    step("The confirmed fact is saved.", None,
         present(sel(text_contains="enicillin") if ios else sel(text_contains="enicillin", within={"resource_id": "memory.list"})))
    shot("Capture both saved memories.")
    tap("Go back to Home.",
        sel(role="button", label="Home", visible=True) if ios else tag("nav.chat", visible=True),
        present(tag("chat.composer.input") if ios else tag("chat.root")))
    new_chat()
    ask("Ask about it in a new chat, which has no history: only the saved memory can answer.",
        "What is my favorite color? Answer in one word.", "teal", 30000, match="eal")
    shot("Capture the recalled memory.")

    # 7. An isolated space does not see the personal memory.
    if not ios:
        dismiss_keyboard("Dismiss the software keyboard.")
    new_space = sel(label="New space") if ios else sel(text="New space")
    tap("Open the space menu.", tag("chat.space", visible=True), present(new_space))
    settle("Let the space menu finish opening.")
    tap("Choose New space.", new_space, present(tag("space.new.name") if ios else tag("space.new.sheet")))
    type_into("Name the space.", "space.new.name", "Work")
    dismiss_keyboard()
    if ios:
        tap("Keep this space's memories separate.", tag("space.new.isolated", visible=True))
    else:
        tap("Keep this space's memories separate.", tag("space.new.isolated", visible=True),
            present(tag("space.new.isolated", properties={"checked": True})))
    shot("Capture the isolated space sheet.")
    tap("Create the space.", tag("space.new.create", visible=True))
    wait("The sheet closes.", tag("space.new.name") if ios else tag("space.new.sheet"), 10000, state="absent")
    step("Kira switched to the new space.", None,
         present(tag("chat.space", label_contains="Work") if ios else tag("chat.space", text_contains="Work")))
    type_into("Ask the same question in the isolated space.", "chat.composer.input",
              "What is my favorite color? If you do not know, reply with exactly: UNKNOWN")
    tap("Send it.", tag("chat.composer.send", visible=True))
    wait("The real model answers.", tag("chat.reply.route"), 30000)
    wait("The turn finished.", tag("chat.composer.voice"), 30000)
    no_error()
    step("The personal memory did not reach the isolated space.", None, absent(sel(text_contains="teal")), 5000)
    step("Not capitalized either.", None, absent(sel(text_contains="Teal")), 5000)
    shot("Capture the isolated space's answer.")
    personal = sel(label="Personal") if ios else sel(text="Personal")
    tap("Open the space menu again.", tag("chat.space", visible=True), present(personal))
    settle("Let the space menu finish opening.")
    tap("Go back to the Personal space.", personal,
        present(tag("chat.space", label_contains="Personal") if ios else tag("chat.space", text_contains="Personal")), 10000)

    return {"version": 1, "target": target, "inputs": [], "steps": steps}


if __name__ == "__main__":
    for target in ("android", "ios"):
        data = flow(target)
        path = f"testing/ui-workflows/{target}/live.yaml"
        with open(path, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False, indent=2)
            f.write("\n")
        print(path, len(data["steps"]), "steps", file=sys.stderr)
