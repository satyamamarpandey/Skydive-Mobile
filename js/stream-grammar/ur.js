// Urdu stream grammar (docs/REALTIME-VOICE-SPEC.md 4.1): connectives, negation, corrections, amount words.
// Machine draft, NOT reviewed by a native speaker (spec risk K2): streaming for this language stays off until a reviewer has gone through
// every list, the negation list first. A missing word fails safe (the text stays one clause and takes today's path); a missing negation does not.
export default {
  lang: 'ur',
  order: 'ov',
  seq: ["پھر", "اس کے بعد", "اس کے بعد پھر", "پھر اس کے بعد", "بعد میں"],
  and: ["اور"],
  converb: ["کھول کر", "کر کے", "جا کر", "کھولکر"],
  starters: ["ٹیپ", "کلک", "بھیجو", "کال", "تلاش"],
  neg: ["مت", "نہیں", "کبھی نہیں", "نا"],
  retract: ["نہیں ٹھہرو", "ٹھہرو", "ایک منٹ", "دراصل", "ایک لمحہ"],
  refer: ["دوسرا والا", "وہ نہیں", "میرا مطلب دوسرا", "نہیں دوسرا"],
  undo: ["کالعدم", "کالعدم کرو", "اسے کالعدم کرو", "انڈو"],
  amountTail: ["بہت", "تھوڑا", "زیادہ", "دو بار", "مزید", "تھوڑی"],
  // Copy of the stop and cancel words of android/core/.../voice/SpokenControl.kt (parseControl in js/stream.js is its port).
  control: {
    stop: ["رکو", "رک جاؤ", "رکیے", "بند کرو", "بند کریں", "روکو", "اسٹاپ", "بس"],
    cancel: ["منسوخ", "منسوخ کرو", "منسوخ کریں", "کینسل", "نہیں", "رہنے دو", "چھوڑو"],
    fill: ["براہ کرم", "پلیز"],
  },
};
