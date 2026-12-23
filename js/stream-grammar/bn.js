// Bengali stream grammar (docs/REALTIME-VOICE-SPEC.md 4.1): connectives, negation, corrections, amount words.
// Machine draft, NOT reviewed by a native speaker (spec risk K2): streaming for this language stays off until a reviewer has gone through
// every list, the negation list first. A missing word fails safe (the text stays one clause and takes today's path); a missing negation does not.
export default {
  lang: 'bn',
  order: 'ov',
  seq: ["তারপর", "এরপর", "তার পরে", "তারপরে", "এর পর"],
  and: ["এবং", "আর"],
  converb: ["খুলে", "করে", "গিয়ে"],
  starters: ["ট্যাপ", "ক্লিক", "পাঠাও", "কল", "খোঁজো"],
  neg: ["না", "নয়", "কখনো", "কখনও"],
  retract: ["না দাঁড়াও", "দাঁড়াও", "এক মিনিট", "আসলে", "এক সেকেন্ড"],
  refer: ["অন্যটা", "ওটা না", "আমি অন্যটা বলছি", "না অন্যটা"],
  undo: ["পূর্বাবস্থায় ফেরাও", "আনডু", "ওটা ফিরিয়ে দাও", "ফিরিয়ে দাও"],
  amountTail: ["অনেক", "একটু", "আরও", "আরো", "দুবার", "বেশি"],
  // Copy of the stop and cancel words of android/core/.../voice/SpokenControl.kt (parseControl in js/stream.js is its port).
  control: {
    stop: ["থামো", "থামুন", "থামাও", "বন্ধ করো", "বন্ধ করুন", "স্টপ", "যথেষ্ট"],
    cancel: ["বাতিল", "বাতিল করো", "বাতিল করুন", "ক্যান্সেল", "না", "থাক", "ছেড়ে দাও"],
    fill: ["দয়া করে", "প্লিজ"],
  },
};
