// Arabic stream grammar (docs/REALTIME-VOICE-SPEC.md 4.1): connectives, negation, corrections, amount words.
// Machine draft, NOT reviewed by a native speaker (spec risk K2): streaming for this language stays off until a reviewer has gone through
// every list, the negation list first. A missing word fails safe (the text stays one clause and takes today's path); a missing negation does not.
export default {
  lang: 'ar',
  order: 'vo',
  seq: ["ثم", "بعد ذلك", "بعدها", "وبعد ذلك", "وبعدها", "ثم بعد ذلك"],
  and: ["و"],
  prefixConj: ["و", "ف"],
  starters: ["المس", "انقر", "ارسل", "اتصل", "ابحث", "اطفئ", "اظهر", "اعرض", "شارك", "اغلق", "اختر", "اقرأ", "قل"],
  neg: ["لا", "لن", "ليس", "ما", "بدون"],
  retract: ["لا انتظر", "انتظر", "لحظة", "لحظه", "في الحقيقة", "اقصد"],
  refer: ["الاخر", "ليس هذا", "ليس ذلك", "اقصد الاخر", "لا الاخر"],
  undo: ["تراجع", "تراجع عن ذلك", "الغ ذلك", "تراجع عن هذا"],
  amountTail: ["كثيرا", "قليلا", "اكثر", "مرتين", "جدا"],
  // Copy of the stop and cancel words of android/core/.../voice/SpokenControl.kt (parseControl in js/stream.js is its port).
  control: {
    stop: ["توقف", "قف", "اوقف", "أوقف", "كفى", "توقف الان", "توقف الآن", "اوقف كل شيء"],
    cancel: ["الغاء", "إلغاء", "الغ", "ألغ", "لا", "انس ذلك", "لا شكرا"],
    fill: ["من فضلك", "لو سمحت"],
  },
};
