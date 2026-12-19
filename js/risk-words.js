// Risk words for the safety gate (data only). Every entry is stored already folded
// (see fold() in textnorm.js; a test checks it), so matching never depends on how
// a label is typed. The English entries are regex fragments, all others are
// literal phrases (spaces match any run of spaces). The lists are machine-drafted
// and fixed by editing this data. A wrong or short word only ever adds a
// confirmation on a control that has no safety label.

const EN = {
  send: String.raw`send(?:s|ing)?|submit(?:s|ting)?|submissions?|repl(?:y|ies|ying)|forward(?:s|ing)?|publish(?:es|ing)?|post(?:s|ing)?|tweet(?:s|ing)?|envía|enviar|envoyer|senden`,
  delete: String.raw`delet(?:e|es|ing|ions?)|remov(?:e|es|ing|al)|eras(?:e|es|ing|ure)|trash(?:es|ing)?|empty(?:ing)?\s+(?:the\s+)?trash|permanently|wipe|factory\s+reset|uninstall(?:s|ing)?|unsubscrib(?:e|es|ing)|borrar|eliminar|supprimer|löschen|cancel(?:s|ing|ling)?\s+(?:my\s+|the\s+|your\s+)?(?:subscriptions?|membership|plan|account|order)`,
  pay: String.raw`buy(?:s|ing)?|purchas(?:e|es|ing)|pay(?:s|ing)?|payments?|checkout|plac(?:e|es|ing)\s+(?:an?\s+|the\s+|your\s+)?orders?|order\s+now|transfer(?:s|ring)?|comprar|pagar|acheter|payer|kaufen|bezahlen`,
  credentials: String.raw`passwords?|passcodes?|pins?|credentials?|(?:api|secret|private)\s+keys?|sign(?:s|ing)?[\s-]*in|log(?:s|ging)?[\s-]*in|logins?`,
  call: String.raw`call(?:s|ing)?|dial(?:s|ing)?`,
};

/** English: regex sources. Other languages: arrays of folded literal phrases. */
export const RISK_WORDS = {
  send: {
    en: EN.send,
    es: ["enviar", "envia", "enviando", "responder", "reenviar", "publicar"],
    pt: ["enviar", "envia", "responder", "encaminhar", "publicar", "postar"],
    fr: ["envoyer", "envoie", "envoyez", "repondre", "transferer", "publier", "poster"],
    de: ["senden", "absenden", "schicken", "antworten", "weiterleiten", "veroffentlichen", "posten"],
    id: ["kirim", "kirimkan", "mengirim", "balas", "teruskan", "posting"],
    tr: ["gonder", "gonderin", "yolla", "yanitla", "ilet", "paylas"],
    hi: ["भेजें", "भेजो", "भेजना", "भेज", "जवाब दें", "उत्तर दें", "पोस्ट करें"],
    ar: ["ارسال", "ارسل", "رد", "نشر", "اعاده توجيه"],
    ru: ["отправить", "отправка", "отправь", "ответить", "переслать", "опубликовать"],
    zh: ["发送", "發送", "提交", "回复", "回覆", "发布", "發佈", "转发", "轉發"],
    ja: ["送信", "送る", "返信", "投稿", "転送"],
    bn: ["পাঠান", "পাঠাও", "পাঠানো", "পাঠাতে", "উত্তর দিন", "জবাব দিন", "ফরওয়ার্ড", "পোস্ট করুন", "প্রকাশ করুন", "পাঠিয়ে দিন", "পাঠিয়ে দাও", "সেন্ড", "প্রেরণ", "জমা দিন"],
    ur: ["بهيجيں", "بهيجو", "ارسال", "ارسال كريں", "جواب ديں", "اگے بهيجيں", "پوسٹ كريں", "شايع كريں", "بهيج ديں", "سينڈ", "جمع كراييں", "روانه كريں"],
  },
  delete: {
    en: EN.delete,
    es: ["borrar", "eliminar", "suprimir", "quitar", "desinstalar", "vaciar papelera"],
    pt: ["excluir", "apagar", "eliminar", "remover", "desinstalar"],
    fr: ["supprimer", "effacer", "retirer", "desinstaller"],
    de: ["loschen", "entfernen", "deinstallieren"],
    id: ["hapus", "menghapus", "buang", "copot"],
    tr: ["sil", "silin", "kaldir", "temizle"],
    hi: ["हटाएं", "हटा दें", "मिटाएं", "डिलीट"],
    ar: ["حذف", "احذف", "ازاله", "مسح", "امسح"],
    ru: ["удалить", "удаление", "стереть", "очистить"],
    zh: ["删除", "刪除", "移除", "清空", "卸载"],
    ja: ["削除", "消去", "アンインストール"],
    bn: ["মুছুন", "মুছে ফেলুন", "মুছে ফেল", "মুছো", "ডিলিট", "সরান", "অপসারণ", "আনইনস্টল", "মুছে দিন", "ডিলেট", "রিমুভ"],
    ur: ["حذف", "حذف كريں", "مٹاييں", "مٹا ديں", "هٹاييں", "ڈيليٹ", "ان انسٹال"],
  },
  pay: {
    en: EN.pay,
    es: ["comprar", "pagar", "pago", "pedir ahora", "realizar pedido", "transferir"],
    pt: ["comprar", "pagar", "pagamento", "finalizar compra", "transferir"],
    fr: ["acheter", "payer", "paiement", "commander", "virement"],
    de: ["kaufen", "bezahlen", "zahlen", "bestellen", "uberweisen"],
    id: ["beli", "bayar", "pembayaran", "pesan sekarang", "transfer"],
    tr: ["satin al", "ode", "odeme", "siparis ver", "havale"],
    hi: ["खरीदें", "भुगतान", "पेमेंट", "ऑर्डर करें"],
    ar: ["شراء", "اشتر", "دفع", "ادفع", "اطلب الان", "تحويل"],
    ru: ["купить", "оплатить", "оплата", "заказать", "перевести"],
    zh: ["购买", "購買", "支付", "付款", "下单", "下單", "转账", "轉賬"],
    ja: ["購入", "支払", "注文", "送金"],
    bn: ["কিনুন", "কিনতে", "ক্রয় করুন", "পেমেন্ট", "পরিশোধ করুন", "অর্থ প্রদান", "অর্ডার করুন", "ট্রান্সফার", "পে করুন", "অর্ডার দিন", "চেকআউট", "পরিশোধ"],
    ur: ["خريديں", "خريداري", "اداييگي", "ادا كريں", "پيمنٹ", "ارڈر كريں", "ابهي ارڈر كريں", "منتقل كريں", "پے كريں", "چيك اوٹ"],
  },
  credentials: {
    en: EN.credentials,
    es: ["contrasena", "iniciar sesion", "clave"],
    pt: ["senha", "iniciar sessao", "entrar"],
    fr: ["mot de passe", "connexion", "se connecter"],
    de: ["passwort", "kennwort", "anmelden", "einloggen"],
    id: ["kata sandi", "sandi", "masuk"],
    tr: ["sifre", "parola", "giris yap", "oturum ac"],
    hi: ["पासवर्ड", "साइन इन", "लॉग इन"],
    ar: ["كلمه المرور", "تسجيل الدخول"],
    ru: ["пароль", "воити", "вход"],
    zh: ["密码", "密碼", "登录", "登入"],
    ja: ["パスワード", "ログイン", "サインイン", "暗証番号"],
    bn: ["পাসওয়ার্ড", "লগ ইন", "লগইন", "সাইন ইন", "পিন", "গোপন কোড"],
    ur: ["پاس ورڈ", "پاسورڈ", "لاگ ان", "ساين ان", "پن"],
  },
  call: {
    en: EN.call,
    es: ["llamar", "llamada"],
    pt: ["ligar", "chamar", "chamada"],
    fr: ["appeler", "appel"],
    de: ["anrufen", "anruf"],
    id: ["panggil", "telepon"],
    tr: ["ara", "arama"],
    hi: ["कॉल", "फोन करें"],
    ar: ["اتصال", "اتصل"],
    ru: ["позвонить", "звонок", "вызов"],
    zh: ["呼叫", "拨打", "撥打", "通话"],
    ja: ["発信", "電話", "通話"],
    bn: ["কল", "কল করুন", "ফোন করুন", "ডায়াল"],
    ur: ["كال", "كال كريں", "فون كريں", "ڈايل"],
  },
};

/** Names of a control that only backs out. Exact match on the folded name. English is handled in safety.js. */
export const BACK_WORDS = {
  es: ["cancelar", "cerrar", "no", "ahora no", "atras", "volver"],
  pt: ["cancelar", "fechar", "nao", "agora nao", "voltar"],
  fr: ["annuler", "fermer", "non", "plus tard", "retour"],
  de: ["abbrechen", "schliessen", "nein", "zuruck", "nicht jetzt"],
  id: ["batal", "batalkan", "tutup", "tidak", "kembali", "nanti"],
  tr: ["iptal", "vazgec", "kapat", "hayir", "geri"],
  hi: ["रद्द करें", "बंद करें", "नहीं", "वापस", "अभी नहीं"],
  ar: ["الغاء", "اغلاق", "لا", "رجوع", "ليس الان"],
  ru: ["отмена", "отменить", "закрыть", "нет", "назад", "не сеичас"],
  zh: ["取消", "关闭", "關閉", "否", "返回"],
  ja: ["キャンセル", "閉じる", "いいえ", "戻る"],
  bn: ["বাতিল", "বাতিল করুন", "বন্ধ করুন", "না", "ফিরে যান", "পিছনে", "এখন নয়"],
  ur: ["منسوخ", "منسوخ كريں", "بند كريں", "نهيں", "واپس", "پيچهے", "ابهي نهيں"],
};

/** Languages written without spaces: matched as substrings. */
export const NO_SPACE = new Set(['zh', 'ja']);
