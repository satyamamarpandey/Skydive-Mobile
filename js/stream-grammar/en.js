// English stream grammar (docs/REALTIME-VOICE-SPEC.md 4.1): connectives, negation, corrections, amount words.
// Machine draft, NOT reviewed by a native speaker (spec risk K2): streaming for this language stays off until a reviewer has gone through
// every list, the negation list first. A missing word fails safe (the text stays one clause and takes today's path); a missing negation does not.
export default {
  lang: 'en',
  order: 'vo',
  seq: ["then", "and then", "after that", "next", "afterwards", "after this"],
  and: ["and"],
  starters: ["tap", "click", "send", "call", "search", "turn", "set", "play", "show", "find", "text", "read", "pause", "close", "select", "switch", "share", "take", "check", "add", "remove", "tell", "ask", "zoom", "swipe", "drag", "hold", "long"],
  neg: ["don't", "dont", "do not", "not", "never"],
  retract: ["no wait", "wait", "hold on", "scratch that", "actually", "wait no", "no"],
  refer: ["the other one", "not that one", "i mean the other one", "no i mean the other one"],
  undo: ["undo", "undo that", "take that back", "undo it"],
  amountTail: ["a lot", "more", "twice", "a bit", "a little", "a little bit", "once more", "one more", "three times", "two times"],
  // Copy of the stop and cancel words of android/core/.../voice/SpokenControl.kt (parseControl in js/stream.js is its port).
  control: {
    stop: ["stop", "stop it", "stop that", "stop now", "stop updraft", "halt", "abort", "stop everything"],
    cancel: ["cancel", "cancel that", "cancel it", "no", "nope", "never mind", "do not", "don't"],
    fill: ["please", "ok", "okay", "hey", "updraft"],
  },
};
