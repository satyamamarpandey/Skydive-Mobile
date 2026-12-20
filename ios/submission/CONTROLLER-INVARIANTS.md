# Controller invariants H1 to H6 and the tests that hold them

**Written but not finished: completion waits for the owner's 9.7 hardware go/no-go.** Every invariant of `docs/NATIVE-APPS-SPEC.md` 7.2 that belongs to the iPhone controller and the board, with the tests (in the app packages or in the firmware's host tests) that fail if it stops being true. A test in `ios/Packages/ControllerKit/Tests/ControllerKitTests/HardeningTests.swift` checks that every name in this table exists in its file, so the table cannot drift. These tests run on Linux with simulated hardware; what a real board does is the owner's device pass (`docs/DEVICE-TEST-CHECKLIST.md`, board section).

Run them: `swift test` in `ios/Packages/{GuideCore,GateKit,BridgeKit,ControllerKit}`; the firmware's host tests with `make -C firmware/hid-bridge test` (or `pio test -e native`).


## H1

The board executes a command only with a valid code under the pairing secret and the next counter value; a bond alone is not enough.

- `firmware/hid-bridge/test/test_session.c::test_counter_must_be_exactly_last_plus_one`
- `firmware/hid-bridge/test/test_session.c::test_a_replayed_motion_frame_does_nothing`
- `firmware/hid-bridge/test/test_session.c::test_hello_under_the_wrong_secret_fails_mac`
- `firmware/hid-bridge/test/test_codec.c::test_mac_detects_every_single_bit_flip_in_a_frame`
- `ios/Packages/BridgeKit/Tests/BridgeKitTests/SafetyTests.swift::testTamperedFramesAreNeverAccepted`
- `ios/Packages/BridgeKit/Tests/BridgeKitTests/SafetyTests.swift::testReplayedAndReorderedFramesAreRefused`
- `ios/Packages/BridgeKit/Tests/BridgeKitTests/SafetyTests.swift::testAFrameKeyedByAnotherSecretIsNeverAccepted`

## H2

The stop button latches; nothing is accepted until the user re-arms on the board; the app cannot re-arm it.

- `firmware/hid-bridge/test/test_state.c::test_press_from_armed_stops_and_latches`
- `firmware/hid-bridge/test/test_latch.c::test_no_authentic_frame_of_any_opcode_and_shape_leaves_stopped`
- `firmware/hid-bridge/test/test_security.c::test_a_reset_restores_the_latch_and_a_power_cycle_does_not`
- `firmware/hid-bridge/test/test_security.c::test_two_presses_stop_even_if_the_app_rearms_the_confirmation_in_between`
- `ios/Packages/BridgeKit/Tests/BridgeKitTests/LinkTests.swift::testStopFromTheAppEndsTheConnectionForGood`
- `ios/Packages/ControllerKit/Tests/ControllerKitTests/SessionTests.swift::testEveryMissingPieceBlocksADriveRun`

## H3

The board releases every key and button within 100 ms of stop, link loss, a missed heartbeat (1.5 s) or the end of any command.

- `firmware/hid-bridge/test/test_state.c::test_stop_releases_everything_in_the_same_call_without_waiting_for_pacing`
- `firmware/hid-bridge/test/test_state.c::test_heartbeat_timeout_is_exactly_1500_ms`
- `firmware/hid-bridge/test/test_state.c::test_heartbeat_timeout_releases_everything`
- `firmware/hid-bridge/test/test_state.c::test_link_loss_from_armed_and_hold_goes_idle_and_releases`
- `firmware/hid-bridge/test/test_commands.c::test_every_command_ends_with_everything_released`
- `ios/Packages/ControllerKit/Tests/ControllerKitTests/GuardTests.swift::testStopMidGestureCancelsTheActionReleasesTheBoardAndSendsNoClick`

## H4

The board has no Wi-Fi, no over-the-air update and no stored macros; it cannot act without a live authenticated command.

- `firmware/hid-bridge/test/test_commands.c::test_unknown_authentic_opcode_is_refused_without_a_strike`
- `firmware/hid-bridge/test/test_commands.c::test_control_commands_reject_payloads`
- `firmware/hid-bridge/test/test_latch.c::test_stopped_board_produces_only_neutral_reports_under_frame_spam`
- `ios/Packages/ControllerKit/Tests/ControllerKitTests/HardeningTests.swift::testTheBoardHasOneApplicationSlotAndNoOverTheAirPartition`
- `ios/Packages/ControllerKit/Tests/ControllerKitTests/HardeningTests.swift::testTheProtocolHasNoOpcodeThatStoresSchedulesOrRepeatsInput`

## H5

The controller never types on a screen with a passcode, password or payment marker, and never uses the pasteboard for text the model wrote unless the user confirmed it.

- `ios/Packages/ControllerKit/Tests/ControllerKitTests/TypingTests.swift::testNoTypingAndNoPasteboardOnAScreenWithAPasswordOrPaymentMarker`
- `ios/Packages/ControllerKit/Tests/ControllerKitTests/TypingTests.swift::testTextTheUserDidNotClearNeverReachesThePasteboard`
- `ios/Packages/ControllerKit/Tests/ControllerKitTests/TypingTests.swift::testThePasteboardItemIsAlwaysLocalOnlyAndExpiresInTenSeconds`
- `ios/Packages/ControllerKit/Tests/ControllerKitTests/ContainmentTests.swift::testNoBridgeCommandIsProducedOnABlockedScreenForAnyOfTwoThousandCommands`
- `ios/Packages/GateKit/Tests/GateKitTests/SecurityReviewI16Tests.swift::testACrowdedScreenCannotPushAPasscodeOrPaymentMarkerOutOfTheBlockedScreenCheck`
- `ios/Packages/ControllerKit/Tests/ControllerKitTests/SecurityReviewI16Tests.swift::testTextThePersonDidNotWriteIsTypedOnlyWhenTheConfirmationShowsAllOfIt`

## H6

The app never sends a motion or key command while its own confirmation is pending; a confirmation for pay or credentials can only be given on the board's button.

- `ios/Packages/ControllerKit/Tests/ControllerKitTests/GuardTests.swift::testNothingIsSentWhileTheAppsOwnConfirmationIsPending`
- `ios/Packages/ControllerKit/Tests/ControllerKitTests/ContainmentTests.swift::testNoMotionCommandIsProducedWhileAConfirmationIsPendingForAnyOfTwoThousandCommands`
- `ios/Packages/ControllerKit/Tests/ControllerKitTests/ConfirmationTests.swift::testAPayConfirmationIsAnsweredOnlyByTheBoardButton`
- `ios/Packages/ControllerKit/Tests/ControllerKitTests/WorkflowRunTests.swift::testTheThreeConfirmationsPerRunLimitApplies`
- `ios/Packages/ControllerKit/Tests/ControllerKitTests/SecurityReviewI16Tests.swift::testAnAnswerByNumberDoesNotCarryOverToAStepThatNowNeedsTheBoardButton`
- `ios/Packages/ControllerKit/Tests/ControllerKitTests/SecurityReviewI16Tests.swift::testTheCodeIsNeverANumberTheConfirmationItselfSays`
