<!-- release-version: 1.7.1.16 -->

## 1.7.1.16: Video calls can be minimized; leaving the chat no longer hangs up

The call page gains a "Minimize" button: the page collapses into a floating mini window at the top-right of WeChat, and one tap brings it back. Leaving the chat window — or even WeChat — no longer ends the call; the call and the frame being generated keep running. While a call is up, that contact's private chat is temporarily locked, while other chats can still generate replies in parallel.

<!-- where -->
- WeChat → any private chat → + → Video call
- WeChat → call page top-left "Minimize" / system back / edge-swipe back
- WeChat → floating mini window at the top-right

<!-- steps -->
1. During a call, tap "Minimize" at the top-left, or press back / swipe back: the page collapses and a mini window (latest frame + timer + red hang-up) appears at the top-right of WeChat.
2. Leave the chat window or even WeChat: the call and the frame being generated continue; tap the mini window after returning to WeChat to restore full screen.
3. While the call is up, sending messages, generating replies, AI compose, red packets and transfers for that contact are blocked with a reminder to hang up first. Other contacts are unaffected and can generate replies at the same time.
4. When a new incoming call arrives during a call, accepting first writes a call-duration record for the current call and then starts the new one; declining leaves the current call running.

## 1.7.1.16: Swipe through the frames of a video call

Every frame generated during the call is kept in order and can be swiped through from side to side, with a capsule indicator showing the position; a newly generated frame automatically snaps to the latest. A spinner shows at the top-right while a frame generates, and the previous frame stays visible. The bubble area is taller (about 3/5 of the screen), frames are shown statically, and the self avatar mini window is gone.

<!-- where -->
- WeChat → any private chat → + → Video call (call page)
- WeChat → the "Call duration" record in the private chat (snapshot)

<!-- steps -->
1. Swipe the frame left or right on the call page or the snapshot page; it snaps to the nearest frame, and the capsule at the top highlights the current position.
2. Tapping the empty area still collapses/expands the bubbles; the bubble area and the input bar ignore horizontal swipes, so you will not flip frames by accident.
3. While a frame generates, a subtle shimmer covers the old frame and a white spinner appears at the top-right; when done, it replaces the old frame and jumps to the latest.

## 1.7.1.16: Contacts can start video calls from private chat; universal media prompts

On the image tier, a contact can now start a video call from a private chat: when the AI reply contains a `[视频来电]` line, the app shows "invites you to a video call" and you can accept or decline. Incoming calls from story replies work the same way. Call lines now have a stricter rule: every line must contain spoken words, parenthesized actions only supplement them, and changing the picture goes in a frame line. All image/video prompts now use universal placeholders — Chinese, English or tags are all fine, and world-book image rules take priority. The preset-mode section also gains an explanation card.

<!-- where -->
- WeChat → Me → Settings → Prompt settings → Private chat / Video call prompt / Story WeChat prompt
- WeChat → any private chat (image tier) → generate reply
- WeChat → Me → Settings → Prompt settings → Unlocked preset mode

<!-- steps -->
1. When a contact starts a call in an image-tier private chat, an "invites you to a video call" prompt appears; accepting opens the call page, declining leaves a "Missed call" record.
2. In a call, every spoken line must contain words; parenthesized actions only supplement them. To change the picture, output a `[视频通话·画面]` line.
3. Inside `[image]` / `[video]`, write Chinese, English or tags as you like; when a world book has image rules, follow them. `${GLOBAL_PROMPT}` and similar tokens in examples are placeholders and should never be output literally.
4. The preset-mode section now explains what it is, how to use it and how it works: before importing, turn off style, mini-summary and choice entries in the preset editor and keep only the jailbreak-related ones.

## 1.7.1.15: Reasoning fix: presets that wrap the reply (think_nya) now split correctly

Fixes reasoning not being detected under some presets: Meowssiah-style presets have the model wrap the whole reply in its own tag (such as `<soliumbra_reply>`), so `<think_nya>` never sits at the start of the message and the previous matcher missed it, mixing the reasoning into the body. As long as each wrapper tag occupies its own line, the reasoning splits as usual. An unclosed tag still leaves everything in the body (matching ST); adding the closing tag manually and saving re-splits automatically, nothing else needed.

<!-- where -->
- Any character floor in the chat page (including hand-edited floors)

<!-- steps -->
1. Generated replies show the reasoning in the collapsed area and the body separately.
2. If an older floor has the reasoning mixed into the body, long-press the floor, choose "Edit", add the closing tag (such as `</think_nya>`) in the text and save — it is re-detected automatically.

## 1.7.1.14: WeChat context injection gets its own settings page; per-window history is now adjustable

WeChat → Me → Settings gains a "WeChat context injection" page that gathers every "how much goes into the context" knob in one place. The chat-history message count shared by WeChat replies and AI ghostwriting is adjustable for the first time: the default rises from 40 to 200 (old archives upgrade to the new default automatically; archives you changed yourself stay untouched), for private and group chats alike. Lower it to save tokens or raise it to remember more.

<!-- where -->
- WeChat → Me → Settings → WeChat context injection

<!-- steps -->
1. Open Me → Settings → WeChat context injection and set the count under "Chat windows" (1-2000).
2. The "Prompt settings" page now holds only the prompts, the content tier and the avatar prompt format; every injection count moved to the "WeChat context injection" page.
3. The story-side counts (200 messages per window, 10 moments posts) live on the same page, with a token estimate and budget warning.

## Moments now carry recent chat history

Moments refresh and interactions now include each window's recent messages: when the AI posts, likes or comments it knows what you just said on WeChat, so the feed tracks the story. The injection is filtered by time first — messages within 1 day of the phone's current time by default — then capped per window (100 newest by default). Adjust the range on the "WeChat context injection" page with a wheel: 0-30 days plus 0-23 hours, with "Unlimited" as the first option (the hours column grays out when you pick it).

<!-- where -->
- WeChat → Me → Settings → WeChat context injection → Moments
- WeChat → Discover → Moments → pull to refresh / interactions

<!-- steps -->
1. Tap "Chat record time range" and pick days and hours on the wheel; "Unlimited" keeps only the per-window cap.
2. "Messages per window" caps what a single window contributes (1-2000).
3. Pull to refresh afterwards: the AI's posts and interactions draw on what you just talked about.

## A leaner prompt settings page

The "Prompt settings" page no longer mixes in injection counts: the nine prompt slots, the content tier and the avatar prompt format stay where they were, while the story and moments injection counts — with their token estimate — moved to the new "WeChat context injection" page. Prompts and amounts each have a home of their own.

<!-- where -->
- WeChat → Me → Settings → WeChat context injection / Prompt settings

<!-- steps -->
1. Compare the two pages in Settings: "Prompt settings" decides what is said, "WeChat context injection" decides how much is carried.
2. The two inputs that used to sit at the bottom of the prompt page now live under the "WeChat → story" group on the "WeChat context injection" page.
