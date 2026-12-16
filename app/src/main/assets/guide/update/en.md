<!-- release-version: 1.7.2.1 -->

## 1.7.2.1 · Reopen a card with scripts

Fixed an addCommandObject error that could occur when a card or preset registered a custom command.

<!-- where -->
- Chat → Choose a character → Sessions

<!-- steps -->
1. Open the same character and select your previous session. You can keep the imported card.
2. Retry the action that triggered the error, such as tapping the card’s start button.

## Use commands provided by scripts

Scripts can call commands by alias and pass results from one command to the next.

<!-- where -->
- Chat → More options → Choose a preset

<!-- steps -->
1. If the card needs a specific preset, select it from More options at the top right.
2. Tap the feature button described by the card. The script runs its commands automatically.

## Identify a script that failed to load

Other scripts keep loading if one fails. The error message names the card or preset and the affected script.

<!-- where -->
- Chat → Loading error message
- Chat → More options

<!-- steps -->
1. Note the source, script name and error message.
2. If the message names a preset, switch presets and retry. For a card error, include the card version and steps to reproduce it in your report.
