<!-- release-version: 1.7.1.10 -->

## 1.7.1.10: Smoother streaming and reasoning display

Plain Markdown replies now update in place while streaming instead of reloading the bubble. Unclosed `<think>` and `<reasoning>` blocks stay inside the collapsible reasoning section during streaming and when you tap Stop, and deleting newly sent or system messages no longer reports false conflicts.

<!-- where -->
- Chat → Streaming reply bubble and Reasoning section
- Chat → Message menu → Delete / Stop

<!-- steps -->
1. Send a message to read replies as they stream in place, and tap the reasoning header to expand or collapse thoughts at any time.
2. Tap "Stop" during generation if needed; unfinished `<think>` or `<reasoning>` text stays in the reasoning section instead of leaking into the reply body.
3. Swipe to newly added character greetings with normal regex rules applied, or delete newly created messages directly from the menu.

## Multi-turn images and provider compatibility

Images stay attached to the exact turn where they were sent across OpenAI-compatible, OpenRouter, Anthropic and Gemini vision requests, with improved handling for relay reasoning fields and in-stream error frames.

<!-- where -->
- Chat → Attach image and send
- Settings → Model services (OpenAI-compatible / OpenRouter / Anthropic / Gemini)

<!-- steps -->
1. Attach an image in Chat with text or on its own; images from earlier turns stay on their original floors without repeating on later messages.
2. Connect through OpenRouter or OpenAI-compatible relays and read both `reasoning` and `reasoning_content` automatically in the reasoning section.
3. Check the displayed error message directly whenever a relay reports rate limits or upstream failures inside an HTTP 200 stream.

## TavernHelper, MVU and Creation stability

MVU and TavernHelper cards no longer wait 15 seconds on turns without variable updates, helper scripts gain generation-stop controls, event constants and runtime permission prompts, and AI Creation batches draft saves so typing stays responsive.

<!-- where -->
- Chat → Character card scripts and frontend bubbles
- Extensions → Permission prompt / Creation → Character and Worldbook editor

<!-- steps -->
1. Chat with MVU or interactive frontend cards as usual; turns without variable writes finish immediately and helper generations can be stopped cleanly.
2. Review and approve or deny the prompt when an imported SillyTavern extension requests provider or network access at runtime.
3. Edit drafts or stop long source extraction in Creation at any time; pending edits and verified chunks are saved automatically before closing or exporting.
