import { defineSource, secrets, settings, SourceError } from "@plugscape/sdk";

const STUDIO = "https://studio.blender.org";
const IMAGES = `${STUDIO}/files/public/thumbnail/`;
const DEMO_VIDEO_BASE = "https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video";
// 卡片和目录使用作品资料中的片长，播放器使用测试流的实测时长。
const DEMO_STREAMS = {
  mp4: { url: `${DEMO_VIDEO_BASE}/mp4/xgplayer-demo-720p.mp4`, durationMs: 90080 },
  hls: { url: `${DEMO_VIDEO_BASE}/hls/xgplayer-demo.m3u8`, durationMs: 90040 },
};

const CATALOG_PAGE_SIZE = 8;
const SEARCH_PAGE_SIZE = 12;
const DEMO_LOGIN_QUERY = "登录测试";
const POSTER_ASPECT = 0.707;
const STILL_ASPECT = 16 / 9;
// 内嵌固定测试图，安装包只有清单和脚本时也能离线验证验证码流程。
const DEMO_CAPTCHA =
  "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAHQAAAAoAgMAAABSuDY4AAAADFBMVEXo7/kcLEmXpbwAAAD5WoNbAAAAuElEQVR4" +
  "2u2SwQ2DMAxFHVRvUJbIFOHQeyolCHWDdoos0R2Ip+x3qCJCy7W9YMmR4ZmfbwuiI34YfcDBDonCRNfSGLXFLQVH" +
  "30ATlGhq0Q+q1M2VelWFoPEndFGgTubV15XqDTQ2rFBzQV4hyvdpaxovtQOuJG89U3zT8JTPiQwEz6D5hoOHdiJi" +
  "PHt+SDGvnttryyIC7VCysk9HScvMAeaXXdWwOapN/rZnK8lUqvbWE9l0/MD/jhf6synM1iEB4AAAAABJRU5ErkJg" +
  "gg==";
const TYPES = {
  "3d": "3D 动画",
  "2d": "2D 动画",
  vfx: "真人特效",
  collection: "短片选集",
  trailer: "预告片",
};
const FILTER_TAGS = ["奇幻", "科幻", "喜剧", "动物", "冒险"];

function mp4(id, seconds, title = "正片") {
  return { id, title, seconds, kind: "mp4" };
}

function hls(id, seconds, title = "正片") {
  return { id, title, seconds, kind: "hls" };
}

const BUNNY_IMAGES = {
  poster: "bd/04/bd0431f8cc0400345741fa9e05036d7e_s.webp",
  still: "92/96/9296b1255fff3ef0e25da43f70616349_m.webp",
};

/** 用于验证界面的固定数据集，覆盖长短标题、封面比例、单片和多段合集。作品 ID 与视频 ID 分别用于打开详情和播放。 */
const WORKS = [
  {
    id: "big-buck-bunny",
    title: "大雄兔 Big Buck Bunny",
    year: "2008",
    type: "3d",
    tags: ["喜剧", "动物", "无对白"],
    badge: "HLS",
    description: "一只住在林间的大兔子不断受到三只小动物捉弄，于是利用林间的道具反击。这部动画由 Blender Institute 制作，全片以动作和音乐讲故事。",
    ...BUNNY_IMAGES,
    videos: [
      mp4("ep-mp4-1", 596, "测试流 · MP4"),
      hls("ep-hls-1", 635, "测试流 · HLS"),
    ],
  },
  {
    id: "dual-line-demo",
    title: "双线路续播测试",
    year: "示例",
    type: "collection",
    tags: ["播放测试"],
    description: "第 1 集可以在两条线路之间接着看。第 2 集在主线路播放 MP4，在备用线路播放 HLS，两条线路分别记忆进度。",
    ...BUNNY_IMAGES,
    project: "big-buck-bunny",
    lines: [
      { id: "primary", name: "主线路" },
      { id: "backup", name: "备用线路" },
    ],
    videos: [
      // 第 1 集的两个入口使用同一段视频，共享同一条时间线。
      {
        ...mp4("dual-line-primary-1", 90, "第 1 集 · 共享进度"),
        lineId: "primary",
        canonicalEpisodeId: "dual-line-1",
      },
      { ...mp4("dual-line-2", 90, "第 2 集 · 独立进度"), lineId: "primary" },
      {
        ...mp4("dual-line-backup-1", 90, "第 1 集 · 共享进度"),
        lineId: "backup",
        canonicalEpisodeId: "dual-line-1",
      },
      // 第 2 集的剧集 ID 相同，解析播放地址时由线路 ID 选出对应格式。
      { ...hls("dual-line-2", 90, "第 2 集 · 独立进度"), lineId: "backup" },
    ],
  },
  {
    id: "spring",
    title: "春天 Spring",
    year: "2019",
    type: "3d",
    tags: ["奇幻", "冒险", "无对白"],
    description: "牧羊女孩和她的狗与古老的精灵相遇。为了让季节继续轮转，她要想办法把春天带回山谷。导演 Andy Goralczyk 从他在德国山区的童年汲取灵感。",
    poster: "b8/49/b84972d44b98524e033df9f2cb031c9d_s.webp",
    still: "ea/65/ea65feaacf95911f39844e2ea97e68b5_m.webp",
    videos: [
      mp4("spring-main", 464),
    ],
  },
  {
    id: "wing-it",
    title: "Wing It!",
    year: "2023",
    type: "3d",
    tags: ["喜剧", "科幻", "无对白"],
    description: "严谨的工程师正在检修航天飞机，一个热衷飞行的闯入者突然造访。两人意外升空，只能在失控的机舱里合作。",
    poster: "5a/7f/5a7f8d34e775b6697359b0b346768b00_s.webp",
    still: "c2/6d/c26d3b56aeb6bc9bf1ba6ee8e27b7ccd_m.webp",
    videos: [
      hls("wing-it-main", 238),
    ],
  },
  {
    id: "sintel",
    title: "寻龙记 Sintel",
    year: "2010",
    type: "3d",
    tags: ["奇幻", "冒险", "龙"],
    description: "流浪少女辛特尔救下一条受伤的幼龙，为它取名斯凯尔。幼龙被带走后，她穿过不同的国度寻找它，并在旅程终点发现了意外的真相。",
    poster: "7b/1a/7b1ac6abc0c220d909b02a9c60500cf9_s.webp",
    still: "03/f7/03f7b0d15c55b428680d4c6bb313f742_m.webp",
    videos: [
      mp4("sintel-main", 888),
      mp4("sintel-making-of", 3506, "幕后 · Making of Sintel"),
    ],
  },
  {
    id: "caminandes",
    project: "caminandes-3",
    title: "Caminandes：羊驼历险选集",
    year: "2013–2016",
    type: "collection",
    tags: ["喜剧", "动物", "无对白"],
    badge: "3 段",
    description: "两部发生在巴塔哥尼亚的羊驼短片。第二部里，科罗设法越过围栏。第三部里，它在寒冬中同一只企鹅争夺浆果。选集还收录第三部的制作特辑。",
    poster: "fe/e4/fee4b4ac994a3876e7fd952988d9ccb9_s.webp",
    still: "6e/84/6e84fd08dda59d66aeb2152cb879f160_m.webp",
    videos: [
      mp4("caminandes-gran-dillama", 146, "第 2 部 · Gran Dillama"),
      mp4("caminandes-llamigos", 150, "第 3 部 · Llamigos"),
      mp4("caminandes-making-of", 286, "幕后 · Llamigos 的制作"),
    ],
  },
  {
    id: "cosmos-laundromat",
    title: "宇宙洗衣房：第一循环 Cosmos Laundromat: First Cycle",
    year: "2015",
    type: "3d",
    tags: ["奇幻", "动物"],
    description: "孤岛上的绵羊弗兰克厌倦了自己的生活。神秘推销员维克多给他一个机会，去体验不同的世界和身份。这部短片是《Cosmos Laundromat》的第一篇章。",
    poster: "94/55/94559f6e2562bfc8498072adcfa56dfa_s.webp",
    still: "75/54/7554352c0ec78a8540a8e5f3b3671927_m.webp",
    videos: [
      mp4("cosmos-laundromat-main", 730),
    ],
  },
  {
    id: "charge",
    title: "充能 Charge",
    year: "2022",
    type: "3d",
    tags: ["科幻", "动作", "无对白"],
    description: "在能源稀缺的城市里，一位老人潜入电池工厂，试图取得一块电池。安保机器人发现了他，工厂也随之封闭。",
    poster: "b5/70/b570f74834b1285d3c7d3b0d2931312f_s.webp",
    still: "ae/13/ae134adfbfa91160947451873ab09c6d_m.webp",
    videos: [
      mp4("charge-main", 263),
    ],
  },
  {
    id: "coffee-run",
    title: "咖啡狂奔 Coffee Run",
    year: "2020",
    type: "3d",
    tags: ["爱情", "无对白"],
    description: "一名年轻女子借着咖啡因的劲头奔跑，过去一段感情中的酸甜回忆在她身边展开。影片用一连串快速变化的场景串起这段关系。",
    poster: "e1/61/e16126cd776e07cb2df9984884302271_s.webp",
    still: "7a/43/7a43fa6b0bc44e62f1cbb21473800e07_m.webp",
    videos: [
      mp4("coffee-run-main", 184),
    ],
  },
  {
    id: "tears-of-steel",
    title: "钢铁之泪 Tears of Steel",
    year: "2012",
    type: "vfx",
    tags: ["科幻", "真人", "动作"],
    badge: "VFX",
    description: "未来的阿姆斯特丹陷入机器人的威胁，一群战士和科学家试图重现一段改变未来的往事。影片结合真人拍摄和 Blender 制作的视觉特效。",
    poster: "a9/bc/a9bc1e6f8c771621f1dc7ed06cfbb11c_s.webp",
    still: "3c/83/3c833d978e7de4b58eaa1a12be541664_m.webp",
    videos: [
      mp4("tears-of-steel-main", 734),
    ],
  },
  {
    id: "agent-327",
    title: "特工 327：理发店行动 Agent 327: Operation Barbershop",
    year: "2017",
    type: "3d",
    tags: ["动作", "喜剧"],
    description: "荷兰特工 327 沿着线索来到阿姆斯特丹一家理发店，殊不知自己一路被雇佣兵跟踪。短片改编自 Martin Lodewijk 的漫画，是长片项目的动画测试。",
    poster: "9c/6c/9c6c0e494cc2603ec7c67c5ef8cf3e24_s.webp",
    still: "37/cd/37cdbd9f849e917fcb4c7269cba43343_m.webp",
    videos: [
      mp4("agent-327-main", 231),
    ],
  },
  {
    id: "glass-half",
    title: "半杯 Glass Half",
    year: "2015",
    type: "3d",
    tags: ["喜剧", "艺术"],
    description: "两位业余评论家走进同一家画廊，看着同样的作品，却总能得出相反的结论。这部短片使用类似手绘卡通的渲染风格。",
    poster: "1d/4e/1d4ee689dd4c0d08ea7357041f040d6b_s.webp",
    still: "ca/e4/cae4b30a27c3a0fe21d494d20b4fce83_m.webp",
    videos: [
      mp4("glass-half-main", 193),
    ],
  },
  {
    id: "hero",
    title: "HERO · Blender Grease Pencil 短片",
    year: "2018",
    type: "2d",
    tags: ["冒险", "手绘"],
    badge: "2D",
    description: "Daniel Martinez Lara 执导的二维手绘短片。影片在三维场景中布置角色与镜头，用 Grease Pencil 绘制角色和画面，展示了 Blender 的二维动画工作流。",
    poster: "47/87/4787fcf7db77c2c751fb052d8313f9df_s.webp",
    still: "d7/ee/d7ee634f13f6adacfaaf8e1017148bdc_m.webp",
    videos: [
      mp4("hero-main", 237),
    ],
  },
  {
    id: "sprite-fright",
    title: "森林惊魂 Sprite Fright",
    year: "2021",
    type: "3d",
    tags: ["奇幻", "黑色喜剧"],
    description: "一群吵闹的年轻人走进偏远森林，遇到看起来温和的蘑菇生物。很快，他们发现自己对这片森林的了解远远不够。",
    poster: "0e/ba/0ebafd023db8012c9cf45729aae3f0a3_s.webp",
    still: "ce/83/ce833b1d7d5862f1c6e64f7d5b8b0fc9_m.webp",
    videos: [
      mp4("sprite-fright-main", 630),
    ],
  },
  {
    id: "dailydweebs",
    title: "The Daily Dweebs",
    year: "2017",
    type: "3d",
    tags: ["喜剧", "动物", "无对白"],
    description: "一只狗经历了一连串情绪起伏。这是一部以角色表情和肢体动作为主的一分钟动画短片。",
    poster: "44/3c/443cbbca1b63fd9091deb826ef4fd0f1_s.webp",
    still: "61/64/6164ee908b8421a93f2914e04d9705ff_m.webp",
    videos: [
      mp4("dailydweebs-main", 60),
    ],
  },
  {
    id: "elephants-dream",
    title: "大象之梦 Elephants Dream",
    year: "2006",
    type: "3d",
    tags: ["科幻", "冒险"],
    description: "两个人在巨大的机械世界中穿行。年长的普罗格把它视为必须遵守规则的地方，年轻的埃莫却对眼前的世界有自己的理解。",
    poster: "18/4e/184ef8780b4449281ed1540a9821d94c_s.webp",
    still: "04/77/0477dfea1d88a94ba1a75f99f433b8f6_m.webp",
    videos: [
      mp4("elephants-dream-main", 654),
    ],
  },
  {
    id: "singularity",
    title: "奇点 Singularity",
    year: "2026",
    type: "3d",
    tags: ["科幻", "冒险", "动物"],
    description: "宇宙异象吞没了小动物冰冷的家园。它开始寻找避难所，途中遇到一群会发光的生物，以及守望它们的神秘存在。",
    poster: "8c/74/8c742e917d90f735b40a6f9e7c34b91e_s.webp",
    still: "b0/e4/b0e42f5463a4dba3adf6386d9dd0f048_m.webp",
    videos: [
      mp4("singularity-main", 391),
    ],
  },
  {
    id: "overgrown",
    title: "Overgrown",
    year: "制作中",
    type: "trailer",
    tags: ["科幻", "冒险"],
    badge: "预告",
    description: "大自然重新占领了曾经由机器人统治的世界。一对意外组成家人的旅伴在其中求生。这一条目收录 Blender Studio 公布的长片先导预告。",
    poster: "f1/ac/f1acf11179e775e253ae4c0b1204acc1_s.webp",
    still: "f1/31/f1313da768aed69ede54ab6c5306df76_m.webp",
    videos: [
      mp4("overgrown-teaser", 81, "先导预告"),
    ],
  },
];

function findWork(id) {
  // 旧版为两种格式各建了一张卡，旧收藏可以继续进入同一部作品。
  const workId = id === "demo-hls" || id === "demo-mp4" ? "big-buck-bunny" : id;
  const work = WORKS.find((item) => item.id === workId);
  if (!work) throw new SourceError("NOT_FOUND", `找不到作品 ${id}`);
  return work;
}

function findVideo(id, lineId) {
  for (const work of WORKS) {
    const video = work.videos.find((item) => item.id === id && (lineId == null || item.lineId === lineId));
    if (video) return video;
  }
  throw new SourceError("NOT_FOUND", `找不到视频 ${id}`);
}

function image(path, aspect) {
  return { url: `${IMAGES}${path}`, aspect };
}

function formatDuration(seconds) {
  const minutes = Math.floor(seconds / 60);
  return `${minutes}:${String(seconds % 60).padStart(2, "0")}`;
}

/** 列表数据按栏目布局选择横版剧照或竖版海报。副标题统一展示年份、时长或合集数量，以及作品类型。 */
function summary(work, layout = "poster") {
  const wide = layout === "wide" || layout === "compact";
  const length = work.lines
    ? `${work.lines.length} 条线路`
    : work.type === "collection" ? `${work.videos.length} 段视频` : formatDuration(work.videos[0].seconds);
  return {
    id: work.id,
    title: work.title,
    subtitle: `${work.year} · ${length} · ${TYPES[work.type]}`,
    cover: wide ? image(work.still, STILL_ASPECT) : image(work.poster, POSTER_ASPECT),
    badge: work.badge,
  };
}

function row(id, title, layout, aspect, works) {
  return { id, title, layout, aspect, items: works.map((work) => summary(work, layout)) };
}

/** 根据线路返回剧集。双线路样例的实际时长交给播放器读取，并为每集启用两种弹幕。 */
function episodes(work, lineId = work.lines?.[0]?.id) {
  return work.videos
    .filter((video) => video.lineId === lineId)
    .map((video, index) => ({
      id: video.id,
      title: video.title,
      index: index + 1,
      durationMs: video.lineId ? undefined : DEMO_STREAMS[video.kind].durationMs,
      canonicalEpisodeId: video.canonicalEpisodeId,
      danmaku: { type: "custom", static: true, stream: true },
    }));
}

function spotlightPage(layout) {
  const style = layout === "wide" ? "wide" : "poster";
  return {
    id: "spotlight",
    type: "screen",
    title: "作品专题",
    blocks: [{
      type: "media",
      title: "Blender 开放电影",
      layout: style,
      aspect: style === "wide" ? STILL_ASPECT : POSTER_ASPECT,
      items: WORKS.slice(0, 8).map((work) => summary(work, style)),
    }],
    actions: [
      { id: "formats", label: "按播放格式浏览", style: "primary" },
      { id: "text-cards", label: "文字卡片", style: "secondary" },
    ],
  };
}

function textCardsPage() {
  // 同一批条目覆盖长标题、缺少副标题，以及插件没有提供封面的情况。
  const items = WORKS.slice(0, 8).map((work, index) => {
    const { id, title, subtitle, badge } = summary(work);
    return { id, title, subtitle: index === 1 ? undefined : subtitle, badge };
  });
  return {
    id: "text-cards",
    type: "screen",
    title: "文字卡片",
    blocks: [
      { type: "media", title: "无封面横排", horizontal: true, items },
      { type: "media", title: "文字网格", layout: "text", items },
    ],
  };
}

function formatsPage(kind) {
  const format = kind === "hls" ? "hls" : "mp4";
  const works = WORKS.filter((work) => work.videos.some((video) => video.kind === format));
  return {
    id: "formats",
    type: "screen",
    title: "播放格式",
    fields: [{
      key: "kind", label: "格式", type: "select", default: format,
      options: [{ label: "HLS", value: "hls" }, { label: "MP4", value: "mp4" }],
    }],
    blocks: [{
      type: "media", title: format.toUpperCase(), layout: "wide", horizontal: true, aspect: STILL_ASPECT,
      items: works.map((work) => summary(work, "wide")),
    }],
    actions: [{ id: "filter", label: "应用筛选", style: "primary" }],
  };
}

function loginPage(signedIn = false, status) {
  if (signedIn) {
    return {
      id: "login", type: "message", title: "示例登录", status: "已通过示例登录验证",
      actions: [{ id: "sign-out", label: "退出示例登录", style: "secondary" }],
    };
  }
  return {
    id: "login",
    type: "captcha",
    title: "填写示例验证码",
    description: "填写图中的四位数字。登录后可搜索「登录测试」验证结果。",
    status,
    imageUrl: DEMO_CAPTCHA,
    fields: [{ key: "code", label: "验证码", type: "text", required: true }],
    actions: [{ id: "verify", label: "验证", style: "primary" }],
    state: { challenge: "demo-captcha" },
  };
}

let homeResult;
let spotlightLayout;

/** 媒体展示示例插件。固定片库便于复测首页、目录、搜索、详情、播放和弹幕链路。 */
export default defineSource({
  async init() {
    // 从宿主读取设置并准备会话内的首页数据，保存设置后由新会话重新读取。
    spotlightLayout = (await settings.get("spotlightLayout")) ?? "poster";
    homeResult = {
      rows: [
        row("open-movies", "Blender 开放电影", "poster", POSTER_ASPECT, WORKS),
        row("fantasy-sci-fi", "科幻与奇幻", "wide", STILL_ASPECT, WORKS.filter(
          (work) => work.tags.includes("科幻") || work.tags.includes("奇幻"),
        )),
        row("quick-watch", "5 分钟内", "compact", 1.5, WORKS.filter(
          (work) => work.type !== "collection" && work.videos[0].seconds < 5 * 60,
        )),
      ],
    };
  },

  async getPage(id, args) {
    switch (id) {
      case "spotlight": return spotlightPage(spotlightLayout);
      case "text-cards": return textCardsPage();
      case "formats": return formatsPage(args.kind);
      case "about": return {
        id, type: "screen", title: "关于示例",
        blocks: [
          { type: "text", text: "示例片库展示 Blender Studio 的作品资料和剧照，播放使用 MP4 和 HLS 测试视频。" },
          { type: "image", url: image(WORKS[0].still, 16 / 9).url, description: WORKS[0].title },
        ],
        actions: [{ id: "show-film", label: "查看示例影片", style: "primary" }],
      };
      case "login": return loginPage(Boolean(await secrets.get("demoLogin")));
      default: throw new SourceError("NOT_FOUND", `找不到页面 ${id}`);
    }
  },

  async onPageEvent(id, event) {
    if (id === "spotlight" && event.actionId === "formats") {
      return { type: "openPage", pageId: "formats", args: { kind: "hls" } };
    }
    if (id === "spotlight" && event.actionId === "text-cards") {
      return { type: "openPage", pageId: "text-cards" };
    }
    if (id === "formats" && event.actionId === "filter") {
      return { type: "update", page: formatsPage(event.values.kind) };
    }
    if (id === "about" && event.actionId === "show-film") {
      return { type: "openMedia", mediaId: WORKS[0].id };
    }
    if (id === "login" && event.actionId === "verify") {
      if (event.state.challenge !== "demo-captcha" || String(event.values.code ?? "").trim() !== "2468") {
        return { type: "update", page: loginPage(false, "验证码不匹配，请重试") };
      }
      await secrets.set("demoLogin", "verified");
      return { type: "close", result: { authenticated: "true" } };
    }
    if (id === "login" && event.actionId === "sign-out") {
      await secrets.delete("demoLogin");
      return { type: "update", page: loginPage() };
    }
    throw new SourceError("NOT_FOUND", `找不到页面操作 ${event.actionId}`);
  },

  async home() {
    return homeResult;
  },

  getChannel(channelId) {
    const channel = homeResult.rows.find((entry) => entry.id === channelId);
    if (!channel) throw new SourceError("NOT_FOUND", `找不到渠道 ${channelId}`);
    const { items, layout, aspect } = channel;
    return { items, layout, aspect };
  },

  async catalogConfig() {
    const all = { label: "全部", value: "all", selected: true };
    return {
      groups: [
        {
          key: "type",
          title: "作品类型",
          options: [
            all,
            ...Object.entries(TYPES).map(([value, label]) => ({ label, value })),
          ],
        },
        {
          key: "kind",
          title: "播放格式",
          options: [all, { label: "HLS", value: "hls" }, { label: "MP4", value: "mp4" }],
        },
        {
          key: "tag",
          title: "题材（多选）",
          multiple: true,
          options: FILTER_TAGS.map((tag) => ({ label: tag, value: tag })),
        },
      ],
    };
  },

  /** 先按作品类型、播放格式与标签筛选，再以字符串偏移量作为下一页游标。多选题材任一命中即可。 */
  async catalog(selection, cursor) {
    const type = selection?.type?.[0] ?? "all";
    const format = selection?.kind?.[0] ?? "all";
    const tags = (selection?.tag ?? []).filter((tag) => FILTER_TAGS.includes(tag));
    const filtered = WORKS.filter((work) =>
      (type === "all" || work.type === type) &&
      (format === "all" || work.videos.some((video) => video.kind === format)) &&
      (tags.length === 0 || tags.some((tag) => work.tags.includes(tag))),
    );
    const start = Number(cursor ?? 0);
    const offset = Number.isInteger(start) && start >= 0 ? start : 0;
    const end = offset + CATALOG_PAGE_SIZE;
    return {
      items: filtered.slice(offset, end).map((work) => summary(work)),
      next: end < filtered.length ? String(end) : null,
    };
  },

  /** 将查询拆为关键词，在标题、年份、类型和题材中匹配全部关键词，再按页切分结果。 */
  async search(query, options) {
    if (String(query ?? "").trim() === DEMO_LOGIN_QUERY) {
      if (!(await secrets.get("demoLogin"))) {
        throw new SourceError("AUTH_REQUIRED", "请先通过示例登录验证", { page: loginPage() });
      }
      return { items: [summary(WORKS[0], spotlightLayout)], hasMore: false };
    }
    const terms = String(query ?? "").trim().toLowerCase().split(/\s+/);
    const filtered = WORKS.filter((work) => {
      const searchable = [
        work.title, work.year, TYPES[work.type], ...work.tags, "Blender 开放电影 示例",
      ].join(" ").toLowerCase();
      return terms.every((term) => searchable.includes(term));
    });
    const page = options?.page;
    const offset = Number.isInteger(page) && page > 1 ? (page - 1) * SEARCH_PAGE_SIZE : 0;
    const end = offset + SEARCH_PAGE_SIZE;
    return {
      items: filtered.slice(offset, end).map((work) => summary(work)),
      hasMore: end < filtered.length,
    };
  },

  /** 返回海报、剧照、简介与剧集。同题材作品按片库顺序选取至多六条作为推荐。 */
  async getDetail(id) {
    const work = findWork(id);
    const related = WORKS.filter((item) =>
      item.id !== work.id && item.tags.some((tag) => work.tags.includes(tag)),
    ).slice(0, 6);
    return {
      id: work.id,
      title: work.title,
      cover: image(work.poster, POSTER_ASPECT),
      backdrop: image(work.still, STILL_ASPECT),
      description: work.description,
      status: `${work.year} · ${TYPES[work.type]}`,
      tags: work.tags,
      episodes: work.lines ? undefined : episodes(work),
      playSources: work.lines?.map((line) => ({ ...line, episodes: episodes(work, line.id) })),
      rows: related.length ? [row("related", "相关作品", "poster", POSTER_ASPECT, related)] : [],
      extras: { projectUrl: `${STUDIO}/projects/${work.project ?? work.id}/` },
    };
  },

  async resolvePlay(episode, options) {
    const video = findVideo(episode.id, options?.lineId);
    const stream = DEMO_STREAMS[video.kind];
    // 两种格式是同一段测试视频，可在播放中按原位置切换。
    const alternativeKind = video.kind === "mp4" ? "hls" : "mp4";
    return {
      url: stream.url,
      kind: video.kind,
      durationMs: video.lineId ? undefined : stream.durationMs,
      alternatives: [{
        id: alternativeKind,
        label: `${alternativeKind.toUpperCase()} 备用地址`,
        url: DEMO_STREAMS[alternativeKind].url,
        kind: alternativeKind,
      }],
    };
  },

  /** 在固定时间点返回滚动、顶部与底部三种测试弹幕，用于复测不同平台的播放叠层。 */
  async getDanmaku(episode) {
    return [
      { timeMs: 1000, mode: "scroll", color: 0xFFFFFF, text: `示例弹幕：${episode.title}` },
      { timeMs: 3000, mode: "scroll", color: 0x66CCFF, size: 22, text: "这是一条滚动弹幕" },
      { timeMs: 5000, mode: "top", color: 0xFFCC00, size: 25, text: "顶部弹幕" },
      { timeMs: 7000, mode: "bottom", color: 0xFF6699, size: 12, text: "底部弹幕" },
      { timeMs: 9000, mode: "scroll", color: 0x99FF99, text: "真机弹幕链路测试" },
      { timeMs: 12000, mode: "scroll", color: 0xFFFFFF, text: "Plugscape demo danmaku" },
    ];
  },

  /** 用定时批次测试播放中的入场和关闭弹幕后释放订阅。 */
  getDanmakuStream(episode, emit) {
    let count = 0;
    function send() {
      emit([{ mode: "scroll", color: 0x79FFBA, size: 18, text: `实时弹幕 ${++count} · ${episode.title}` }]);
    }
    send();
    const timer = setInterval(send, 3000);
    return () => clearInterval(timer);
  },
});
