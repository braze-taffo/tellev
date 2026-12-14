<!-- release-version: 1.7.2 -->

## 1.7.2 · WeChat in each session

Each chat session has its own virtual phone with separate contacts, group chats and Moments.

<!-- where -->
- WeChat → Contacts → Add contact
- WeChat → Discover → Moments

<!-- steps -->
1. Open a chat session, then add a contact in WeChat. Under Me, you can also generate contacts from world book entries with AI.
2. Chat once in the main conversation. A reply with a time tag sets the phone clock. You can also tap the time notice to set it manually.
3. Open a contact to chat or post in Moments. To disable the phone, turn off Use WeChat in Settings → Models and presets.

## Illustrate replies automatically

ComfyUI can turn [image]description[/image] into an image. Without a workflow, the tag stays visible as text.

<!-- where -->
- Settings → Models and presets → Image gen (engine & model) → Connect
- Chat input → More tools → Media preview

<!-- steps -->
1. Create a preset, enter your ComfyUI URL and load an API-format workflow JSON. Try it on the Test tab.
2. Use Basic to control automatic generation. For manual images, choose ComfyUI or NovelAI.
3. In Media preview, browse by message or retry failed items. Open Library for all images and videos in this session.

## Quick replies and immersive chat

Save phrases as buttons and hide the controls while reading a long conversation.

<!-- where -->
- Chat → More options → Manage quick replies
- Settings → Appearance → Immersive chat

<!-- steps -->
1. Add an insert reply, then tap its button above the input bar. For a reply that asks for extra text, place %input% where that text should go.
2. Tap Sessions in the chat header to check message counts or switch sessions.
3. Immersive chat is off by default. Once enabled, scroll away from the bottom to hide the bars. Double-tap the message area or return to the bottom to restore them.

## Preset regex and request logs

Toggle rules bundled with your preset. If a model request fails, check its status code and duration.

<!-- where -->
- Extensions → Preset regex
- Settings → Data → About → Run log

<!-- steps -->
1. Select a preset with embedded rules, then toggle them in Extensions. Global rules run first, followed by preset and character rules.
2. When you change Tavern Helper settings, active character scripts receive the new settings.
3. Check recent requests in Run log. Saved logs and exported summaries omit request and response bodies.
