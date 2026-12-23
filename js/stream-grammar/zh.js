// Chinese stream grammar (docs/REALTIME-VOICE-SPEC.md 4.1): connectives, negation, corrections, amount words.
// Machine draft, NOT reviewed by a native speaker (spec risk K2): streaming for this language stays off until a reviewer has gone through
// every list, the negation list first. A missing word fails safe (the text stays one clause and takes today's path); a missing negation does not.
export default {
  lang: 'zh',
  order: 'vo',
  seq: ["然后", "然後", "接着", "接著", "之后", "之後", "再"],
  and: [],
  starters: ["点击", "发送", "打电话", "搜索", "播放", "显示", "分享", "关闭", "选择", "阅读", "放大", "设置", "拨打", "查找"],
  neg: ["不要", "别", "別", "不", "没", "没有", "不用", "不能", "不想"],
  retract: ["不对", "等一下", "等等", "等下", "哦不", "不是"],
  refer: ["另一个", "不是那个", "我是说另一个", "不是这个", "另外那个"],
  undo: ["撤销", "撤销刚才的", "撤回", "撤销那个", "撤销它"],
  amountTail: ["很多", "一点点", "一点", "更多", "两次", "稍微"],
  // Copy of the stop and cancel words of android/core/.../voice/SpokenControl.kt (parseControl in js/stream.js is its port).
  control: {
    stop: ["停", "停止", "停下", "停下来", "别动", "住手", "暫停", "停止吧"],
    cancel: ["取消", "不", "不要", "算了", "不用了", "取消吧", "取消它"],
    fill: ["请", "马上"],
    compact: true,
  },
};
