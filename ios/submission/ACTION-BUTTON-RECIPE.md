# Shortcut recipes: Action Button, Back Tap, Siri (phase I6)

All three need the app set up once (onboarding done, a provider chosen, its host allowed) because an action never allows a host for you. If something is missing, the action
says what and sends nothing; where it can, it queues the consent screen for the next time you open Updraft.

## A. "Screenshot, explain, speak" without a broadcast (Action Button or Back Tap)

1. Shortcuts app > **+** > name it "Explain my screen".
2. Add **Take Screenshot**.
3. Add **Explain screenshot** (Updraft). Set *Screenshot* to the result of the previous action. Leave *Question* empty to use "What should I do on this screen?", or type your own.
4. Add **Speak Text** with the result of the previous action (or **Show Result** to read it).
5. Assign it: **Settings > Action Button > Shortcut > Explain my screen**, or **Settings > Accessibility > Touch > Back Tap > Double Tap > Explain my screen**.

What happens: the screenshot goes to your chosen provider once (a single picture, no broadcast, nothing kept), the answer comes back as plain text. Limits: it explains one still picture; it cannot see what happens next. For a step-by-step guide use B.

## B. Start a guide by voice or button

The actions Updraft adds to Shortcuts are **Ask Updraft** (opens the guide tab, with your question if you give one), **Start guide** (a goal), **Stop guide** and **Explain screenshot**.

- Say **"Hey Siri, ask Updraft"** (opens the guide tab), or **"Hey Siri, start a guide with Updraft"** and say your goal. The app opens with your goal ready and asks for the broadcast consent; the first broadcast always needs your tap on the system picker.
- On the Action Button: Shortcuts > **Start guide** with *Goal* set to **Ask Each Time**, assign it as above.
- **Control Center:** edit Control Center > add **Updraft Guide**. Turning it on opens Updraft on the guide tab; turning it off stops the session and ends the broadcast.

## C. Stop

**"Hey Siri, stop Updraft"**, the Stop button on the Live Activity, the Control Center control, the red status bar (tap it to stop recording), or Stop in the app. Any one is enough.

## Safety notes

- An action never changes settings, keys, the provider or consent.
- "Explain screenshot" and the share sheet send a picture to your provider only after you allowed that host in the app.
- Shortcut phrases are English for now; other languages after native review.
