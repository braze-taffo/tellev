<!-- tellev onboarding guide. Format: `## ` starts a page; `<!-- where -->` is followed by entry points,
     `<!-- steps -->` by usage steps. Translate the prose only — never touch the `## ` lines or any
     `<!-- -->` marker in this file. -->

## Step 1 · Connect a model

Tellev uses your own model service. At startup, tap Details on the permission screen to choose what each plugin can do.

<!-- where -->
- Settings → Models and presets → Manage model service configs
- Extras → Plugin Center → Permissions

<!-- steps -->
1. Add a configuration and enter the API URL, key and model name.
2. Go back to Models and presets and select it under Quick switch config.
3. If you declined a permission you now need, you can change it in the Plugin Center.

## Step 2: Get your first character

Import an existing card, write one yourself or have the AI draft one for you.

<!-- where -->
- The Cards tab, or Open Characters on an empty Chat tab
- Cards tab, top right: "Import character card"
- Cards tab: "New Character" at the bottom, "AI Create" in the top bar

<!-- steps -->
1. Open the Cards tab and tap "Import character card" in the top right to pick a PNG or JSON card from your files. You can also use SillyTavern cards.
2. To write your own, tap "New Character" and fill in the name, persona and first message.
3. Not sure where to start? Tap "AI Create" in the top bar, describe the idea in one sentence and edit the result.

## Step 3: Start chatting

The Chat tab is the main screen — pick a character, open a session and send messages here.

<!-- where -->
- The Chat tab at the bottom

<!-- steps -->
1. Open Chat and tap a character to start or continue a conversation.
2. Type in the box at the bottom and hit send to start the conversation.
3. "Sessions" in the top bar creates or deletes sessions. "More options → Switch persona" changes who you are.
4. "More options" also holds the chat background, persona switching and long-term memory.

## Step 4: Worth trying

Beyond chatting, a few features are worth setting up early.

<!-- where -->
- Settings → Models and presets → Image gen (engine & model)
- Extras → Long-term memory
- The Books tab at the bottom
- Settings → Appearance
- Extras → Import regex

<!-- steps -->
1. Configure a ComfyUI workflow or NovelAI in Settings → Models and presets → Image gen (engine & model). In chat, tap More tools → Generate image. Control automatic images on the ComfyUI Basic tab.
2. Turn on long-term memory in Extras to help the model recall earlier details.
3. Use a world book to give a character background information.
4. Choose Classic or DSH under Settings → Appearance, and adjust light/dark mode, bubble opacity and interface language there.
5. Choose a JSON under "Extras → Import regex", review it and select Global or Character. Same-name rules are replaced within that scope.
