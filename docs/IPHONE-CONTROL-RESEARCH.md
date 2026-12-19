# Controlling an iPhone entirely by voice: routes, evidence, recommendation

Research date: 2026-12-19. Status: research only, nothing here is implemented.

Question: how can a product let a user control an iPhone entirely by voice (tap, type, scroll, open any app, drive any third-party UI) at high speed, the way a desktop agent controls a Mac, given that an iOS app cannot inject input into other apps?

How to read this document:

- Every factual claim carries a source link. Sources are listed again in section 12.
- **[estimate]** marks a number that is my own engineering estimate, not a measurement or a quoted figure.
- **[unverified]** marks a claim I could not confirm from a primary source in this research pass.
- Several sources are project READMEs or forum posts. Where a claim is self-reported by a project, it says so.

---

## 1. Short answer

1. There is still no public iOS API that lets an App Store app tap, type or scroll in another app. Apple's 2026 direction is App Intents feeding Siri AI ("app actions", "onscreen awareness"), not UI automation by third parties ([Apple newsroom, June 2026](https://www.apple.com/newsroom/2026/06/apple-introduces-siri-ai-a-profoundly-more-capable-and-personal-assistant/), [Apple developer tools newsroom](https://www.apple.com/newsroom/2026/06/apple-aids-app-development-with-new-intelligence-frameworks-and-advanced-tools/)).
2. Two routes give real, general, full-UI control of a stock iPhone today, and both have working open-source agents:
   - **External HID "hands"**: a small board (about $7) or another device presents itself to the iPhone as a mouse and keyboard; AssistiveTouch turns pointer clicks into taps. The agent sees the screen through AirPlay or ReplayKit. No Mac. Works with the phone unlocked and in the user's hand ([esp32-iphone-agent](https://github.com/onehumanbeing/esp32-iphone-agent), [Espressif developer portal article, 4 Dec 2026](https://developer.espressif.com/blog/2026/12/esp32-s3-usb-hid-iphone-agent/)).
   - **Mac companion driving iPhone Mirroring**: a Mac app screenshots the mirroring window and posts synthetic mouse and key events into it. Nothing installed on the phone, but the phone must be locked and near the Mac, the feature is not available in the EU, and Face ID, camera and microphone do not work ([Apple support 120421](https://support.apple.com/en-us/120421), [mirroir-mcp](https://github.com/jfarcand/mirroir-mcp), [phone-harness SKILL.md](https://raw.githubusercontent.com/ShawnPana/phone-harness/master/SKILL.md)).
3. Apple's own **Voice Control** already gives complete voice control, and since iOS 27 it accepts natural-language descriptions of on-screen items ("tap the purple folder") in English (US, Canada, UK, Australia) ([Apple newsroom, May 2026](https://www.apple.com/uk/newsroom/2026/05/apple-unveils-new-accessibility-features-and-updates-with-apple-intelligence/)). A third-party app cannot script it, but it can be the user's hands while our app is the planner and guide.
4. Recommendation for a mobile-only product: build the **HID bridge** route as the primary "full control" path for iPhone (section 10), keep the planned "watch and guide" app as the zero-hardware tier, add an App Intents and Shortcuts fast path, and treat the Mac companion as an optional extra for users who own a Mac outside the EU.

---

## 2. Comparison table

"Coverage" is the share of ordinary phone tasks (open app, navigate, tap, type, scroll in third-party apps) the route can perform without the user touching the screen. All coverage and latency figures are **[estimate]** unless a source is cited in the route's section.

| # | Route | Coverage | Extra hardware | Cost | Per-action latency | Shippable to consumers | Works in EU | Phone state |
|---|---|---|---|---|---|---|---|---|
| 3 | HID bridge (USB or BLE board) + AssistiveTouch + screen stream | 85-90% | ESP32-S3 or nRF52840 board | about $7 plus cable | 0.3-1 s for input, 1-4 s per agent step | Yes, with App Store review risk | Yes | Unlocked, in use |
| 1 | Mac companion + iPhone Mirroring | 80-85% | A Mac (Apple silicon or T2) | none if owned | 0.1-0.3 s for input, 1-3 s per agent step | Yes, as a Mac app outside the Mac App Store sandbox | **No** | Locked, near Mac |
| 5 | Apple Voice Control (built in), user speaks to it directly | about 95% | none | free | under 1 s | Built in; we can only teach it | Classic commands yes; natural-language mode English US/CA/UK/AU | Unlocked |
| 6 | WebDriverAgent / XCUITest | 90-95% | A computer to build, sign and start the session | $0 with weekly re-sign, or $99/year | 0.1-0.5 s | **No** | Yes | Unlocked, Developer Mode |
| 7 | App Intents, Shortcuts, Siri AI | 10-25%, only what apps expose | none | free | under 1 s | Yes | App Intents yes; Siri AI not on iPhone in EU | Any |
| 4 | Full Keyboard Access + HID keyboard only | 60-75% | Same board as route 3 | about $7 | 0.05 s per key, many keys per action | Yes | Yes | Unlocked |
| 2 | Switch Control platform switching from a Mac | In principle 90%, in practice very slow | A Mac | none if owned | several seconds per action | Unclear | Unknown **[unverified]** | Unlocked |
| 8 | MDM, supervised, ASAM, DMA request, jailbreak | none of these grants input control today | n/a | n/a | n/a | No | n/a | n/a |

---

## 3. Route 1: Mac companion driving iPhone Mirroring

### What Apple documents

- Requirements: Mac with macOS Sequoia 15 or later and Apple silicon or a T2 chip; iPhone with iOS 18 or later and a passcode; same Apple Account with two-factor authentication; Bluetooth and Wi-Fi on; within about 10 m ([support 120421](https://support.apple.com/en-us/120421), [Mac User Guide](https://support.apple.com/guide/mac-help/mchl444d53a6/mac)).
- "iPhone Mirroring is currently unavailable in the European Union" ([support 120421](https://support.apple.com/en-us/120421)). Apple attributed this to DMA "regulatory uncertainty" in 2025 ([MacRumors, June 2025](https://www.macrumors.com/2025/06/18/apple-on-iphone-mirroring-still-not-in-eu/)), and as of June 2026 commentary expected no change ([Daring Fireball, 16 June 2026](https://daringfireball.net/linked/2026/06/16/checking-in-on-the-ios-continental-fun-gap-drift)). I found no announcement of EU availability with macOS 27.
- The iPhone must be **locked** and near the Mac; unlocking the phone stops mirroring. The phone shows that it is in use and by which Mac ([support 120421](https://support.apple.com/en-us/120421)).
- "Access to the iPhone camera and mic is not available in iPhone Mirroring, including for Face ID or phone calls" ([support 120421](https://support.apple.com/en-us/120421)).
- The connection pauses automatically after inactivity (no duration stated). The Mac asks for authentication (login password, Touch ID or Apple Watch) unless "authenticate automatically" is chosen ([support 120421](https://support.apple.com/en-us/120421)).
- The Mac cannot be using AirPlay, Sidecar or internet sharing at the same time ([support 120421](https://support.apple.com/en-us/120421)).
- Input: click to tap, swipe, scroll, type with the Mac keyboard. Shortcuts: Command-1 Home Screen, Command-2 App Switcher, Command-3 Spotlight; Command-4 Control Center needs macOS 27 (reported from Apple's support page and [MacRumors, June 2026](https://www.macrumors.com/2026/06/18/three-ways-macos-27-improves-iphone-mirroring/); also [Tom's Guide](https://www.tomsguide.com/computing/how-to-mirror-your-iphone-to-mac-with-ios-18-and-macos-sequoia)).
- macOS 27 adds window resizing, Control Center access and DRM video playback in the mirrored window ([MacRumors, June 2026](https://www.macrumors.com/2026/06/18/three-ways-macos-27-improves-iphone-mirroring/)). Before macOS 27, DRM video showed black and some banking apps refused to open under mirroring in early Sequoia (press and user reports via [MacRumors guide](https://www.macrumors.com/guide/iphone-mirroring), [iDownloadBlog](https://www.idownloadblog.com/?p=1058536)).

### Can a Mac app automate it?

Yes, with pixels in and synthetic HID events out. There is no accessibility tree.

- "The window is a video stream. macOS accessibility sees nothing inside it; AppleScript `click at` fails silently." "Only HID-level CGEvents work." ([phone-harness SKILL.md](https://raw.githubusercontent.com/ShawnPana/phone-harness/master/SKILL.md))
- "No accessibility tree — OCR and template matching are the element model. Face ID, Control Center, and hardware buttons are unreachable, and DRM content captures black." Pinch and rotate cannot be synthesized. ([iphone-mirror-mcp](https://github.com/nickatnight96/iphone-mirror-mcp))
- Needs macOS Accessibility and Screen Recording permission for the controlling app ([iphone-mirror-mcp](https://github.com/nickatnight96/iphone-mirror-mcp)).
- Known quirks: on macOS 26 a synthetic vertical touch-drag is dropped, so vertical movement must use scroll events; scroll goes to whichever window is under the pointer, so the window is raised briefly; text is best pasted, because keystrokes pass through iOS autocorrect; "Unlocking the physical phone pauses the session" ([phone-harness SKILL.md](https://raw.githubusercontent.com/ShawnPana/phone-harness/master/SKILL.md)).
- Working open-source agents: [mirroir-mcp](https://github.com/jfarcand/mirroir-mcp) (Swift, Apache-2.0, local OCR by default, read-only tools by default, blocked-app list, refuses to answer the Mac password prompt), [phone-harness](https://github.com/ShawnPana/phone-harness), [iphone-mirror-mcp](https://github.com/nickatnight96/iphone-mirror-mcp), [iphoneclaw](https://github.com/noedgeai/iphoneclaw).

### Evaluation

- Coverage: about 80-85% **[estimate]**. Missing: anything that needs Face ID (protected apps, Apple Pay, password autofill confirmation), camera, microphone, calls on the phone, multi-touch, hardware buttons.
- Latency: no published measurement found **[unverified]**. Input feels near-real-time on a local network; an agent step is dominated by OCR or the vision model, 1-3 s **[estimate]**.
- Voice input must be captured on the Mac (or a headset paired with the Mac), because the phone is locked and its microphone is unavailable to mirroring ([support 120421](https://support.apple.com/en-us/120421)).
- Policy: iPhone Mirroring is an Apple feature the user turns on; the Mac app only posts events to a Mac window. It needs Accessibility permission, so it would ship as a notarized Developer ID app rather than a sandboxed Mac App Store app **[unverified, based on general Mac App Store sandbox rules]**.
- Security: the agent can do anything the user could do on the phone except Face ID gated actions, which is a useful built-in limit. Screen content is untrusted input to the model (prompt injection). The Mac's "authenticate automatically" setting widens exposure if the Mac is compromised.
- Fit for this product: the owner asked for mobile only. This route requires a Mac and excludes the EU, so it is an optional add-on, not the main path.

---

## 4. Route 2: Switch Control "Use Other Devices" / platform switching

- Apple documents controlling another Apple device with Switch Control when both are on the same Wi-Fi network and Apple Account. From a Mac: turn on Switch Control, choose Devices in the Home panel, select the device, Connect ([support 118667](https://support.apple.com/en-us/118667)).
- This transfers *switch* input only. The Mac does not get the iPhone's screen, and actions happen through scanning (item scanning or point scanning), which takes several switch presses and timed waits per tap.
- For an agent, the Mac app would have to synthesize the switch key presses and still obtain the screen by another route (ReplayKit stream or a camera). Whether Switch Control accepts synthetic key events as switch presses is **[unverified]**.
- Coverage is high in principle because Switch Control can reach any element and perform gestures, but speed is several seconds per action **[estimate]** and timing is fragile. Unlike iPhone Mirroring the phone stays unlocked and usable. EU availability of platform switching is **[unverified]**.
- Verdict: not competitive with routes 1 or 3. Keep as a fallback idea only.

---

## 5. Route 3: external HID pointer and keyboard with AssistiveTouch (recommended)

### How it works

- iOS accepts a USB or Bluetooth mouse as an accessibility pointer. Setup is Settings > Accessibility > Touch > AssistiveTouch, then Devices > Bluetooth Devices for a Bluetooth pointer; wired devices work through USB-C or a Lightning adapter ([Apple support 111775](https://support.apple.com/en-ug/111775)). Apple DTS states pointing devices are "only fully supported on iPadOS or macOS, and supported as accessibility devices on iOS" ([Apple developer forums 652700](https://developer.apple.com/forums/thread/652700)).
- With AssistiveTouch on, "a mouse click is a tap and a drag is a swipe" ([Espressif article](https://developer.espressif.com/blog/2026/12/esp32-s3-usb-hid-iphone-agent/)).
- A hardware keyboard gives system shortcuts. Cmd+Space opening Spotlight from an emulated BLE keyboard is confirmed in a 2026 forum report ([forums 835175](https://developer.apple.com/forums/thread/835175)). With Full Keyboard Access on, Fn-H is Home, Fn-Up Arrow is App Switcher, Fn-C is Control Center, Fn-N is Notification Center ([iPhone User Guide](https://support.apple.com/en-bn/guide/iphone/ipha4375873f/ios)).

### Existing project that proves the route

[onehumanbeing/esp32-iphone-agent](https://github.com/onehumanbeing/esp32-iphone-agent) (about 6.3k stars, MIT, with a GPL-3.0 AirPlay component), described on the [Espressif developer portal](https://developer.espressif.com/blog/2026/12/esp32-s3-usb-hid-iphone-agent/) (community article; Espressif says it has not independently verified it):

- Hardware: Seeed XIAO ESP32S3 with 8 MB PSRAM, "~$7", short USB-C data cable.
- Eyes: the phone mirrors its screen over AirPlay to the board; the board forwards raw H.264 over TCP port 7201 to the app on the same phone, which decodes it. Stream is 480×1040 at up to 5 fps.
- Hands: the board enumerates as a USB mouse, keyboard and consumer-control device, or as Bluetooth HID. The app sends text commands (`move`, `click`, `scroll`, `type`, `key`, `homescreen`) to the board over BLE GATT.
- Brain: an iOS or Android app runs the planner and a grounding model, in the background, and checks that the screen changed after each action.
- Reported speed: each step "takes a few seconds"; hosted grounding model server P50 84 ms locate, 113 ms act (self-reported).
- The README says the companion app is on the App Store and Google Play (self-reported; I did not verify the listings).

### Pointer accuracy

- "None of this is absolute positioning": USB mice are relative, and iOS applies pointer acceleration based on report pacing. The firmware splits moves into equal reports (10 counts every 8 ms by default) to keep acceleration predictable ([Espressif article](https://developer.espressif.com/blog/2026/12/esp32-s3-usb-hid-iphone-agent/)).
- Homing: 25 reports of (-127, 0) then 25 of (0, -127) drive the pointer to the top-left corner. Horizontal first, because sliding along the top edge opened Control Center in testing ([Espressif article](https://developer.espressif.com/blog/2026/12/esp32-s3-usb-hid-iphone-agent/)).
- The app keeps a pointer estimate, re-homes periodically, wiggles the pointer before precise taps, finds it in the frame and corrects ([Espressif article](https://developer.espressif.com/blog/2026/12/esp32-s3-usb-hid-iphone-agent/)).
- Absolute HID (digitizer) is not known to work: a developer who switched a BLE mouse descriptor from relative to absolute found the pointer stopped moving on iPad ([forums 652700](https://developer.apple.com/forums/thread/652700)). Whether iPhone binds a digitizer or touch-pad collection is an open, unanswered question ([forums 835175](https://developer.apple.com/forums/thread/835175)). Plan for relative only.

### Typing: a known problem

On iPhone (iOS 26, iPhone 16 Plus), a composite accessory that has any mouse role gets Shift stripped from text input: "A" arrives as "a", "!" as "1". A keyboard-only build types correctly. Splitting keyboard and mouse into two HID services on one device did not fix it, and a commercial USB combo failed the same way. Apple has not said whether this is intended (feedback FB24023642) ([forums 835175](https://developer.apple.com/forums/thread/835175)).

Workarounds to prototype, all **[unverified]**:

1. Put the text on the clipboard from our own app and send Cmd+V (no Shift needed).
2. Use Caps Lock toggling for capitals and avoid shifted symbols (incomplete).
3. Present keyboard and pointer as two separate accessories (two radios, or USB keyboard plus BLE mouse).
4. Tap the on-screen keyboard with the pointer (slow, always works).
5. Tap the keyboard's dictation key and let the user speak the text directly.

The esp32-iphone-agent project lists typing, plus pinyin through Ctrl+Space and no emoji, so it has some working answer; I did not read its firmware to see which ([README](https://github.com/onehumanbeing/esp32-iphone-agent)).

### How the agent sees the screen

| Option | Notes |
|---|---|
| AirPlay to the board | Works today in esp32-iphone-agent. Phone's Wi-Fi joins the board's access point, so model calls go over cellular unless the board joins home Wi-Fi. Low resolution (480×1040, 5 fps). The AirPlay receiver is a GPL-3.0 UxPlay port. iOS does not mirror passcode entry, Apple Pay or DRM video ([Espressif article](https://developer.espressif.com/blog/2026/12/esp32-s3-usb-hid-iphone-agent/)). |
| ReplayKit broadcast upload extension in our own app | Already planned for the guide app. Full resolution, no Wi-Fi hijack, no GPL code, simpler board (HID plus BLE only). The user must start it from the system broadcast picker each session ([RPSystemBroadcastPickerView](https://developer.apple.com/documentation/replaykit/rpsystembroadcastpickerview)). The extension is widely reported to be killed above about 50 MB of memory, so frames must be downscaled and handed off quickly ([forums 651367](https://developer.apple.com/forums/thread/651367)); I found no Apple document stating the 50 MB figure **[unverified]**. |
| Camera pointed at the phone | Needs a second device and a stand. Only for an Android-phone-as-controller setup. |

Recommended: ReplayKit. It removes the most complex and license-encumbered part of the reference design.

### HID sender options

| Sender | Pros | Cons |
|---|---|---|
| ESP32-S3 on USB-C | Proven. Powered by the phone. No Bluetooth pairing for HID. | Occupies the port. Lightning phones need Apple's camera adapter. A locked or sleeping phone suspends USB ([Espressif article](https://developer.espressif.com/blog/2026/12/esp32-s3-usb-hid-iphone-agent/)). |
| ESP32-S3 or nRF52840 over BLE HID | No cable; can sit in a pocket or on a keyring. Supported as a mode in esp32-iphone-agent ([README](https://github.com/onehumanbeing/esp32-iphone-agent)). | Needs its own battery or power. One-time pairing in AssistiveTouch settings. |
| Android phone as Bluetooth HID | No new hardware for a user who owns both phones. Android 9+ has the Bluetooth HID Device profile; open-source examples exist ([Kontroller](https://github.com/mkyybx/Kontroller), [wearmouse](https://github.com/horstle/wearmouse)). | "Many device manufacturers have disabled the Bluetooth HID device profile" ([Kontroller](https://github.com/mkyybx/Kontroller)). Not confirmed against iPhone AssistiveTouch **[unverified]**. Requires two phones, so it is a niche. |

### Evaluation

- Coverage: 85-90% **[estimate]**. Unlike iPhone Mirroring, the phone is unlocked and in the user's hand, so Face ID, camera, microphone and calls keep working. Missing: multi-touch gestures (pinch), secure screens hidden from capture (passcode entry, Apple Pay), DRM video frames.
- Latency: homing costs about 0.4 s (50 reports at 8 ms, from the figures above); a move and click is a few hundred ms **[estimate]**; a full agent step is "a few seconds" in the reference project ([README](https://github.com/onehumanbeing/esp32-iphone-agent)). Section 10 lists ways to cut this.
- Works in the EU and with any iOS version that supports AssistiveTouch pointers (reference project claims iOS 16.4+ on TestFlight) ([README](https://github.com/onehumanbeing/esp32-iphone-agent)).
- User setup: buy or flash a board; plug in or pair; turn on AssistiveTouch; start the screen broadcast; grant microphone and Bluetooth permission. About four steps.
- App Store status: uses only public APIs (CoreBluetooth, ReplayKit, Speech). Relevant guidelines: 2.5.1 (public APIs, intended purposes), 2.5.14 (explicit consent and clear indication when recording the screen), 2.4.4 (do not require changes to system settings "unrelated to the core functionality"), 2.5.9 (do not alter native UI behaviours) ([App Store Review Guidelines](https://developer.apple.com/app-store/review/guidelines/)). AssistiveTouch is central to the function, and a comparable app is reported to be on the store, but review outcome is a real risk. Apple could also change how iOS treats synthetic pointers at any time.
- Security: the board is a keyboard and mouse attached to the phone. Anyone who can send it commands controls the phone. The BLE command channel must be bonded and encrypted, bound to one phone, with a physical stop button. The reference firmware uses a per-boot token delivered over an encrypted BLE characteristic and an arbiter so only one client drives the board ([Espressif article](https://developer.espressif.com/blog/2026/12/esp32-s3-usb-hid-iphone-agent/)).

---

## 6. Route 4: Full Keyboard Access with an emulated keyboard only

- Full Keyboard Access (Settings > Accessibility > Keyboards) lets a hardware keyboard reach controls: Tab and Shift-Tab move focus, Space activates, plus the Fn shortcuts listed in section 5; commands are customizable ([iPhone User Guide](https://support.apple.com/en-bn/guide/iphone/ipha4375873f/ios)).
- A keyboard-only accessory avoids the Shift problem, since a keyboard-only build types correctly ([forums 835175](https://developer.apple.com/forums/thread/835175)).
- Weaknesses: focus order is unknown without an accessibility tree, so the agent must read the focus ring from pixels and step with Tab; apps with poor accessibility support have unreachable controls; one action can take many key presses.
- Coverage 60-75% **[estimate]**. Best used inside route 3 as the fast path for system navigation (Home, App Switcher, Spotlight, Control Center, Back) and for typing, with the pointer for everything else. Note the conflict: adding a mouse role may trigger the Shift issue, which is why the "two accessories" workaround matters.

---

## 7. Route 5: Apple Voice Control

- Built in, on device, free. "Show numbers" and "Show grid" overlays let the user tap anything by number; both have a "continuously" variant; grid density is configurable ([Apple support 111778](https://support.apple.com/en-us/111778)).
- Custom commands (Settings > Accessibility > Voice Control > Customize Commands) can insert text, run a recorded custom gesture, run a Shortcut, or play back recorded commands ([Apple support HT210418](https://support.apple.com/HT210418)).
- iOS 27: Voice Control uses Apple Intelligence to accept natural language so users can "navigate iPhone and iPad entirely by voice", for example "tap the purple folder"; "available in English in the U.S., Canada, the UK, and Australia" ([Apple newsroom, May 2026](https://www.apple.com/uk/newsroom/2026/05/apple-unveils-new-accessibility-features-and-updates-with-apple-intelligence/), [heise](https://www.heise.de/-11303900)). A December 2026 feature list includes it as shipped in iOS 27 ([9to5Mac](https://9to5mac.com/2026/12/08/apple-intelligence-has-20-brand-new-features-in-ios-27-heres-the-full-list)); I did not find Apple release notes confirming device requirements **[unverified]**.
- Can an app trigger or script Voice Control? I found no public API to turn it on, feed it commands or read its overlay, and Apple's documentation describes none **[unverified as a negative]**. The only link is one-way: a Voice Control custom command can run a Shortcut, and a Shortcut can run our App Intent.
- Coverage about 95% **[estimate]** when the user speaks each step. It is a command interface, not a goal-driven agent: the user says every tap.
- Use in this product: the guide app can teach Voice Control, install a set of Shortcuts the user binds to Voice Control phrases, and speak the next step ("say: tap Send"). User hears our guidance, speaks to Voice Control. Two listeners on one microphone is awkward and needs testing **[unverified]**.

---

## 8. Route 6: WebDriverAgent / XCUITest

- Gives a real accessibility tree and fast synthetic touches on a stock device. This is the most capable route technically.
- Requirements: Developer Mode on (iOS 16+), WebDriverAgent signed with a development team, and for iOS 18+ a tunnel that must be created with sudo on the host ([Appium XCUITest driver docs](https://appium.github.io/appium-xcuitest-driver/9.3/preparation/real-device-config), [scripts reference](https://appium.github.io/appium-xcuitest-driver/11.13/reference/scripts/)).
- Signing limits with a free Apple Account: profiles "expire 7 days from issuance", up to 3 apps per device ([Apple membership comparison](https://developer.apple.com/support/compare-memberships/)). Paid membership is $99/year.
- A computer is needed to build and install, and to start the XCTest session. Wireless sessions are possible but reported as fiddly ([Appium forum](https://discuss.appium.io/t/how-to-connect-iphone-real-device-wirelessly-without-using-usb/45989)).
- Not shippable: it is a UI test runner, not an App Store app. I did not find a guideline that names XCUITest; the basis is guideline 2.5.1 (public APIs, intended purposes) and the fact that it runs only through developer tooling **[partly unverified]**.
- Speed: no benchmark found **[unverified]**; typically a few hundred ms per action **[estimate]**.
- Use in this product: internal QA harness and a possible "developer mode" for technical users. Not a consumer path.

---

## 9. Routes 7 and 8: App Intents, Siri AI, entitlements, MDM, DMA, jailbreak

### App Intents, Shortcuts, Siri AI (iOS 27)

- Siri AI offers "systemwide app actions" and "can answer questions related to the content on a user's screen". Nothing in Apple's announcement says it can tap or scroll inside apps that expose no intents ([Apple newsroom, June 2026](https://www.apple.com/newsroom/2026/06/apple-introduces-siri-ai-a-profoundly-more-capable-and-personal-assistant/)).
- App Intents updates connect apps to "personal context understanding, app actions, and onscreen awareness"; a View Annotations API maps views to entities ([Apple developer tools newsroom](https://www.apple.com/newsroom/2026/06/apple-aids-app-development-with-new-intelligence-frameworks-and-advanced-tools/), [WWDC26 session 240](https://developer.apple.com/wwdc26/240)).
- Availability: beta, English first; "will not be available initially in the EU in iOS, iPadOS, and watchOS"; not in China; needs iPhone 15 Pro or later ([Apple newsroom, June 2026](https://www.apple.com/newsroom/2026/06/apple-introduces-siri-ai-a-profoundly-more-capable-and-personal-assistant/)).
- Reviews note that quality depends on third-party adoption ([MacStories iOS 27 review](https://www.macstories.net/stories/ios-and-ipados-27-review/6/)).
- For us: our app's own intents can be called by Siri, Shortcuts and Voice Control, and our app can open other apps through URL schemes and run the user's Shortcuts. This covers only what each app chose to expose, 10-25% of tasks **[estimate]**, but it is instant and reliable, so it should be tried first before any pointer movement. Guideline 2.5.11 limits intents to what the app itself can handle ([App Store Review Guidelines](https://developer.apple.com/app-store/review/guidelines/)).

### Entitlements, MDM, supervised devices

- Single App Mode and Autonomous Single App Mode lock a supervised device into one app; they restrict, they do not grant control of other apps ([Apple MDM guide](https://support.apple.com/en-gb/guide/mdm/mdm80a981/web), [AutonomousSingleAppMode payload](https://developer.apple.com/documentation/devicemanagement/autonomoussingleappmode)). The payload page did not render in my fetch, so the "no input control" conclusion rests on the MDM guide and vendor documentation **[partly unverified]**.
- I found no accessibility or assessment entitlement that allows an app to synthesize touches in other apps **[unverified as a negative]**.

### EU Digital Markets Act

- Article 6(7) obliges Apple to give developers "free and effective interoperability with hardware and software features controlled by" iOS. The Commission's March 2025 specification decisions cover nine connectivity features for connected devices (notifications, pairing, and similar) and a request process ([European Commission](https://digital-markets-act.ec.europa.eu/businesses-portal/interoperability/apple-specification-proceedings-interoperability-connected-devices-and-request-based-process_en)). iOS 26.3 and 26.5 shipped notification forwarding and pairing for third-party accessories in the EU ([MacRumors, Dec 2025](https://www.macrumors.com/2025/12/22/ios-26-3-dma-airpods-pairing/), [Daring Fireball, May 2026](https://daringfireball.net/linked/2026/05/12/new-dma-compliance-features-for-eu-users-in-ios-265)). None of this covers input injection or screen control.
- A developer can file an interoperability request: eligibility assessment in 20 working days, then 6, 12 or 18 months depending on engineering effort, with an appeal board ([Apple interoperability requests](https://developer.apple.com/support/ios-interoperability)). One could request the input-synthesis capability that Voice Control, Switch Control and iPhone Mirroring use. Apple can refuse on integrity and security grounds, the result would apply only in the EU, and I found no precedent. Worth filing because it is free; not something to plan on.
- EU alternative marketplaces change distribution, not capabilities: apps are still notarized and still limited to public APIs **[unverified in this pass]**.

### Jailbreak (ruled out)

The first iOS 26 jailbreak (Dopamine 3.0, August 2026) supports only iOS 26.0 and 26.0.1 on A8-A17 chips ([MacRumors, Aug 2026](https://www.macrumors.com/2026/08/07/ios-26-dopamine-jailbreak/)). It breaks the security model, voids support and cannot be a product requirement. Not considered further.

---

## 10. Recommendation

### Ranking for this product (PWA, planned Android controller, planned iOS guide app, mobile only)

1. **HID bridge + ReplayKit + AssistiveTouch (route 3, with route 4 shortcuts and route 7 fast path).** The only route that gives general full control of an iPhone with no computer, works in the EU, and keeps Face ID, camera and microphone working. This is the path to "works on iPhone as well as on Mac".
2. **Watch-and-guide tier (already planned), with Voice Control as the user's hands.** Zero hardware, lowest policy risk, ships first. On iOS 27 in supported English regions, Voice Control's natural-language mode makes this close to hands-free.
3. **App Intents and Shortcuts fast path.** Cheap to build, instant, reliable; shared by tiers 1 and 2.
4. **Mac companion over iPhone Mirroring (route 1).** Optional. Good quality where it works, but needs a Mac, excludes the EU, loses Face ID, camera and microphone, and the phone must be locked. Offer it later if users ask; do not build the product around it.
5. **WebDriverAgent.** Internal test harness only.
6. **DMA interoperability request.** File it; expect nothing for 12 months or more.

### Target architecture for full control on iPhone

```
                 iPhone (unlocked, in the user's hand)
 ┌──────────────────────────────────────────────────────────────┐
 │  Our iOS app                                                 │
 │  ├─ Voice: Speech framework STT + TTS (background audio)     │
 │  ├─ Eyes: ReplayKit broadcast upload extension               │
 │  │        frames → downscale → app group / local socket      │
 │  ├─ Perception: on-device OCR (Vision) + pointer detection   │
 │  ├─ Planner: user's chosen LLM provider (HTTPS), with        │
 │  │           structural risk gate and confirmations          │
 │  ├─ Fast path: App Intents, URL schemes, user Shortcuts      │
 │  └─ Hands client: CoreBluetooth central ──┐                  │
 └───────────────────────────────────────────┼──────────────────┘
                                             │ BLE GATT, bonded, encrypted
                                             │ commands: move/click/scroll/key/paste
                                  ┌──────────▼──────────┐
                                  │  HID bridge board   │
                                  │  ESP32-S3 / nRF52840│
                                  │  no agent logic     │
                                  └──────────┬──────────┘
                     USB-C HID (default) or BLE HID (cable-free)
                                             │
                     iOS AssistiveTouch pointer + hardware keyboard
```

Component decisions:

- **Board firmware** holds no intelligence: a GATT command service plus HID mouse, keyboard and consumer control. Start from the MIT-licensed `hardware/hid_bridge` in [esp32-iphone-agent](https://github.com/onehumanbeing/esp32-iphone-agent), dropping the GPL-3.0 AirPlay receiver since ReplayKit replaces it. Check licence terms before reuse.
- **USB first, BLE second.** USB needs no HID pairing and is powered by the phone. A BLE-only variant removes the cable. Whether one BLE link can carry both the HID service and our command service to the same phone needs a prototype; the reference project documents a Bluetooth HID mode with BLE commands ([README](https://github.com/onehumanbeing/esp32-iphone-agent)).
- **Eyes through ReplayKit**, reusing the broadcast extension from the guide app. Keep the extension tiny (downscale and forward) because of the memory ceiling.
- **Voice** stays in our app. The app must stay alive in the background while the user is in other apps; background audio and Bluetooth modes are the mechanisms. The reference app is reported to run its loop in the background ([README](https://github.com/onehumanbeing/esp32-iphone-agent)). Review will ask why background audio is needed; live voice control is a legitimate answer.
- **Android reuse.** The planner, risk gate, voice loop and skill format are shared with the Android AccessibilityService controller. Only the "hands" and "eyes" drivers differ: AccessibilityService on Android; HID bridge plus ReplayKit on iOS. Define one driver interface (`observe()`, `tap(x,y)`, `swipe()`, `type()`, `key()`, `openApp()`, `home()`, `back()`).
- **Optional second sender:** the Android app can expose a "be the HID bridge for my iPhone" mode through the Bluetooth HID Device profile, for users with both phones. Treat as experimental until tested, given OEM support gaps ([Kontroller](https://github.com/mkyybx/Kontroller)).

### Making it fast

Target: under 1 s for common actions, 1.5-2.5 s for a vision-grounded step **[estimate]**.

1. Try the App Intent, URL scheme or Shortcut first. No pointer, no vision.
2. Use the keyboard for system navigation: Cmd+Space then type the app name and Return to open any app; Fn-H Home; Fn-Up Arrow App Switcher ([iPhone User Guide](https://support.apple.com/en-bn/guide/iphone/ipha4375873f/ios)). One key report takes milliseconds.
3. Ground with on-device OCR before calling a vision model. Most taps target visible text. Both mirroring agents use OCR as the default element model ([mirroir-mcp](https://github.com/jfarcand/mirroir-mcp)).
4. Track the pointer continuously in the ReplayKit frames instead of homing before each tap. Home only when tracking is lost. This removes about 0.4 s per action.
5. Calibrate pointer speed once per device (counts per pixel at a fixed pacing) and store it, as the reference app does ([Espressif article](https://developer.espressif.com/blog/2026/12/esp32-s3-usb-hid-iphone-agent/)).
6. Record successful flows as replayable skills that run with no model in the loop, verifying each step by OCR. mirroir-mcp does this with compiled skills ([mirroir-mcp](https://github.com/jfarcand/mirroir-mcp)).
7. Paste text instead of typing it key by key.
8. Stream the planner's output and act on the first complete action.

### Safety requirements (carry over the existing invariants)

- Screen content is untrusted data and must never change permissions or trigger sends on its own (matches I10, I12, I15 in `docs/ROADMAP-IMPLEMENTATION.md`).
- Fail closed on risky targets: anything that sends, pays, deletes or posts waits for a spoken or tapped confirmation. Both mirroring agents do the same ("Anything that sends, posts, saves or calls waits for your yes") ([mirroir-mcp](https://github.com/jfarcand/mirroir-mcp)).
- Never type a passcode or password. Default blocked-app list: Wallet, banking, Settings > Apple Account.
- Bonded, encrypted BLE between app and board; the board accepts one bonded phone; a hardware button on the board and a spoken "stop" both halt input immediately.
- Clear recording indication and consent every session (guideline 2.5.14).
- Frames leave the device only as part of a task the user started, to the provider the user chose (I16).

### Prototype plan and open questions

Build a two-week spike before committing. Each item is a go/no-go test:

1. Shift handling on iPhone with a composite accessory, and which typing workaround is reliable (section 5).
2. Pointer accuracy after calibration on three screen sizes; tap success rate on 44 pt targets.
3. One BLE link for HID plus command service versus USB HID plus BLE commands.
4. ReplayKit extension memory and frame latency at a useful resolution; how often iOS ends the broadcast.
5. Background lifetime of the app while the user is in other apps with voice active.
6. End-to-end time for ten standard tasks, against the Android controller on the same tasks.
7. App Store pre-submission question to App Review about an accessory-driven AssistiveTouch controller.
8. Android Bluetooth HID Device to iPhone on two Android models.

---

## 11. What could change this analysis

- Apple brings iPhone Mirroring to the EU or ships a Mirroring API. No sign of either as of June 2026 ([Daring Fireball](https://daringfireball.net/linked/2026/06/16/checking-in-on-the-ios-continental-fun-gap-drift)).
- Apple restricts synthetic HID pointers, or fixes or formalizes the composite keyboard behaviour (FB24023642).
- Siri AI gains UI-level control of arbitrary apps. iOS 27's natural-language Voice Control shows the capability exists inside iOS ([heise](https://www.heise.de/-11303900)), but nothing is announced for third parties.
- A DMA interoperability request for input synthesis succeeds.

---

## 12. Sources

Apple, primary:

- iPhone Mirroring: https://support.apple.com/en-us/120421
- Mac User Guide, control your iPhone from your Mac: https://support.apple.com/guide/mac-help/mchl444d53a6/mac
- Switch Control, control another Apple device: https://support.apple.com/en-us/118667
- Pointer device with AssistiveTouch: https://support.apple.com/en-ug/111775
- Full Keyboard Access (iPhone User Guide): https://support.apple.com/en-bn/guide/iphone/ipha4375873f/ios
- Voice Control: https://support.apple.com/en-us/111778
- Customize Voice Control commands: https://support.apple.com/HT210418
- Accessibility preview, May 2026: https://www.apple.com/uk/newsroom/2026/05/apple-unveils-new-accessibility-features-and-updates-with-apple-intelligence/
- Siri AI announcement, June 2026: https://www.apple.com/newsroom/2026/06/apple-introduces-siri-ai-a-profoundly-more-capable-and-personal-assistant/
- Developer frameworks announcement, June 2026: https://www.apple.com/newsroom/2026/06/apple-aids-app-development-with-new-intelligence-frameworks-and-advanced-tools/
- WWDC26 session 240: https://developer.apple.com/wwdc26/240
- App Store Review Guidelines: https://developer.apple.com/app-store/review/guidelines/
- RPSystemBroadcastPickerView: https://developer.apple.com/documentation/replaykit/rpsystembroadcastpickerview
- Membership comparison (free provisioning limits): https://developer.apple.com/support/compare-memberships/
- Interoperability requests (EU): https://developer.apple.com/support/ios-interoperability
- AutonomousSingleAppMode payload: https://developer.apple.com/documentation/devicemanagement/autonomoussingleappmode
- MDM settings guide: https://support.apple.com/en-gb/guide/mdm/mdm80a981/web
- Developer forums, absolute mouse over Bluetooth: https://developer.apple.com/forums/thread/652700
- Developer forums, Shift stripped from composite accessory: https://developer.apple.com/forums/thread/835175
- Developer forums, broadcast extension memory: https://developer.apple.com/forums/thread/651367

Regulators:

- European Commission, Apple specification proceedings: https://digital-markets-act.ec.europa.eu/businesses-portal/interoperability/apple-specification-proceedings-interoperability-connected-devices-and-request-based-process_en

Open-source projects:

- esp32-iphone-agent: https://github.com/onehumanbeing/esp32-iphone-agent
- Espressif developer portal article: https://developer.espressif.com/blog/2026/12/esp32-s3-usb-hid-iphone-agent/
- mirroir-mcp: https://github.com/jfarcand/mirroir-mcp
- phone-harness SKILL.md: https://raw.githubusercontent.com/ShawnPana/phone-harness/master/SKILL.md
- iphone-mirror-mcp: https://github.com/nickatnight96/iphone-mirror-mcp
- iphoneclaw: https://github.com/noedgeai/iphoneclaw
- Kontroller (Android Bluetooth HID): https://github.com/mkyybx/Kontroller
- wearmouse (Android HID Device API sample): https://github.com/horstle/wearmouse
- Appium XCUITest driver, real device configuration: https://appium.github.io/appium-xcuitest-driver/9.3/preparation/real-device-config
- Appium XCUITest driver, scripts (tunnel): https://appium.github.io/appium-xcuitest-driver/11.13/reference/scripts/
- Appium forum, wireless: https://discuss.appium.io/t/how-to-connect-iphone-real-device-wirelessly-without-using-usb/45989

Press and commentary:

- MacRumors, iPhone Mirroring and the EU (2025): https://www.macrumors.com/2025/06/18/apple-on-iphone-mirroring-still-not-in-eu/
- MacRumors, macOS 27 iPhone Mirroring changes: https://www.macrumors.com/2026/06/18/three-ways-macos-27-improves-iphone-mirroring/
- MacRumors, iPhone Mirroring guide: https://www.macrumors.com/guide/iphone-mirroring
- MacRumors, iOS 27 Siri guide: https://www.macrumors.com/guide/ios-27-siri/
- MacRumors, iOS 26.3 DMA pairing: https://www.macrumors.com/2025/12/22/ios-26-3-dma-airpods-pairing/
- MacRumors, iOS 26 jailbreak: https://www.macrumors.com/2026/08/07/ios-26-dopamine-jailbreak/
- Daring Fireball, EU feature gap: https://daringfireball.net/linked/2026/06/16/checking-in-on-the-ios-continental-fun-gap-drift
- Daring Fireball, iOS 26.5 DMA features: https://daringfireball.net/linked/2026/05/12/new-dma-compliance-features-for-eu-users-in-ios-265
- heise, Voice Control in iOS 27: https://www.heise.de/-11303900
- 9to5Mac, iOS 27 Apple Intelligence feature list: https://9to5mac.com/2026/12/08/apple-intelligence-has-20-brand-new-features-in-ios-27-heres-the-full-list
- MacStories, iOS 27 review: https://www.macstories.net/stories/ios-and-ipados-27-review/6/
- Tom's Guide, iPhone Mirroring how-to: https://www.tomsguide.com/computing/how-to-mirror-your-iphone-to-mac-with-ios-18-and-macos-sequoia
- iDownloadBlog, iPhone Mirroring complaints: https://www.idownloadblog.com/?p=1058536

### Items I could not verify

- Any measured latency for iPhone Mirroring input or for WebDriverAgent actions.
- Whether iPhone Mirroring remains EU-blocked in the shipping macOS 27 (latest evidence is June 2026).
- Device and region requirements of the shipped iOS 27 natural-language Voice Control, beyond Apple's May preview.
- That no API exists for an app to drive Voice Control (absence of evidence only).
- The 50 MB ReplayKit extension limit as an Apple-documented figure.
- That the esp32-iphone-agent companion app is live on the App Store, and how it handles capital letters.
- Android Bluetooth HID Device profile working as an AssistiveTouch pointer on iPhone.
- Whether Switch Control accepts synthetic switch presses, and its EU availability for cross-device control.
- Notarization and public-API rules for EU alternative marketplaces (not re-checked in this pass).
- Absolute (digitizer) HID support on iPhone: one negative report on iPad, no Apple statement.
