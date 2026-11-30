import type { DanmakuComment, DanmakuStreamCleanup, Episode, LiveDanmakuComment } from "@plugscape/sdk";

/** 用固定时间点测试滚动、顶部、底部弹幕，以及不同基础字号的缩放。 */
export function getDanmaku(episode: Episode): DanmakuComment[] {
  return [
    { timeMs: 1000, mode: "scroll", color: 0xffffff, text: `示例弹幕：${episode.title}` },
    { timeMs: 3000, mode: "scroll", color: 0x66ccff, size: 22, text: "这是一条滚动弹幕" },
    { timeMs: 5000, mode: "top", color: 0xffcc00, size: 25, text: "顶部弹幕" },
    { timeMs: 7000, mode: "bottom", color: 0xff6699, size: 12, text: "底部弹幕" },
    { timeMs: 9000, mode: "scroll", color: 0x99ff99, text: "真机弹幕链路测试" },
    { timeMs: 12000, mode: "scroll", color: 0xffffff, text: "Plugscape demo danmaku" },
  ];
}

/** 订阅时先推送一条，随后定期推送，由宿主按收到时的播放位置显示。 */
export function getDanmakuStream(
  episode: Episode,
  emit: (comments: LiveDanmakuComment[]) => void,
): DanmakuStreamCleanup {
  let count = 0;
  function send() {
    count += 1;
    emit([{ mode: "scroll", color: 0x79ffba, size: 18, text: `实时弹幕 ${count} · ${episode.title}` }]);
  }
  send();
  const timer = setInterval(send, 3000);
  // 离开播放页或关闭弹幕时，宿主调用清理函数释放该播放会话的定时器。
  return () => clearInterval(timer);
}
