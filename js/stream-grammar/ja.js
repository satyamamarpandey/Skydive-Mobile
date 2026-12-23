// Japanese stream grammar (docs/REALTIME-VOICE-SPEC.md 4.1): connectives, negation, corrections, amount words.
// Machine draft, NOT reviewed by a native speaker (spec risk K2): streaming for this language stays off until a reviewer has gone through
// every list, the negation list first. A missing word fails safe (the text stays one clause and takes today's path); a missing negation does not.
export default {
  lang: 'ja',
  order: 'ov',
  seq: ["そして", "それから", "次に", "その後", "そのあと", "続いて"],
  and: [],
  starters: ["タップ", "クリック", "送って", "電話", "検索"],
  neg: ["ないで", "ない", "ません", "ずに"],
  retract: ["いや待って", "待って", "ちょっと待って", "やっぱり", "間違えた"],
  refer: ["もう一つの方", "そっちじゃない", "あっちの方", "もう一方"],
  undo: ["元に戻して", "元に戻す", "アンドゥ", "さっきのを戻して"],
  amountTail: ["たくさん", "少し", "もっと", "二回", "2回", "大きく"],
  // Copy of the stop and cancel words of android/core/.../voice/SpokenControl.kt (parseControl in js/stream.js is its port).
  control: {
    stop: ["止まって", "止めて", "ストップ", "停止", "やめて", "止まれ", "とまって", "とめて"],
    cancel: ["キャンセル", "取り消し", "取り消して", "いいえ", "やめておく", "きゃんせる", "やっぱりやめる"],
    fill: ["お願いします", "ください", "すぐ"],
    compact: true,
  },
};
