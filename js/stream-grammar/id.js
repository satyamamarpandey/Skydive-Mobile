// Indonesian stream grammar (docs/REALTIME-VOICE-SPEC.md 4.1): connectives, negation, corrections, amount words.
// Machine draft, NOT reviewed by a native speaker (spec risk K2): streaming for this language stays off until a reviewer has gone through
// every list, the negation list first. A missing word fails safe (the text stays one clause and takes today's path); a missing negation does not.
export default {
  lang: 'id',
  order: 'vo',
  seq: ["lalu", "kemudian", "setelah itu", "habis itu", "abis itu"],
  and: ["dan", "serta"],
  starters: ["ketuk", "klik", "kirim", "telepon", "telpon", "cari", "nyalakan", "matikan", "putar", "tampilkan", "bagikan", "tutup", "pilih", "baca", "hubungi", "aktifkan", "nonaktifkan"],
  neg: ["jangan", "tidak", "bukan", "tak", "gak", "nggak"],
  retract: ["tidak tunggu", "tunggu", "sebentar", "tunggu sebentar", "sebenarnya", "eh tunggu", "maksudku"],
  refer: ["yang lain", "bukan yang itu", "maksudku yang lain", "bukan itu"],
  undo: ["batalkan itu", "urungkan", "urungkan itu", "kembalikan", "undo"],
  amountTail: ["banyak", "sedikit", "dua kali", "jauh"],
  // Copy of the stop and cancel words of android/core/.../voice/SpokenControl.kt (parseControl in js/stream.js is its port).
  control: {
    stop: ["berhenti", "stop", "hentikan", "berhenti sekarang", "cukup", "berhenti updraft"],
    cancel: ["batal", "batalkan", "tidak", "jangan", "lupakan", "nggak jadi"],
    fill: ["tolong", "updraft"],
  },
};
